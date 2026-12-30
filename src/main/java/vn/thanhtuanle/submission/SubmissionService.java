package vn.thanhtuanle.submission;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import vn.thanhtuanle.common.constant.Permissions;
import vn.thanhtuanle.common.enums.SubmissionResult;
import vn.thanhtuanle.common.exception.ErrorCode;
import vn.thanhtuanle.oj.common.identity.IdentityUnavailableException;
import vn.thanhtuanle.oj.common.identity.PublicUser;
import vn.thanhtuanle.oj.common.identity.PublicUserClient;
import vn.thanhtuanle.oj.common.web.error.AppException;
import vn.thanhtuanle.oj.common.web.error.ResourceNotFoundException;
import vn.thanhtuanle.oj.common.web.payload.PageResponse;
import vn.thanhtuanle.oj.common.web.payload.PageSizes;
import vn.thanhtuanle.entity.Language;
import vn.thanhtuanle.entity.Submission;
import vn.thanhtuanle.judge.CheckerLanguages;
import vn.thanhtuanle.judge.JudgeService;
import vn.thanhtuanle.messaging.JudgingPubSub;
import vn.thanhtuanle.messaging.KafkaTopics;
import vn.thanhtuanle.messaging.event.SubmissionRequestedEvent;
import vn.thanhtuanle.messaging.outbox.OutboxWriter;
import vn.thanhtuanle.oj.common.security.CurrentUser;
import vn.thanhtuanle.submission.dto.SubmissionListItemDto;
import vn.thanhtuanle.submission.dto.SubmissionRequestDto;
import vn.thanhtuanle.submission.dto.SubmissionResponseDto;
import vn.thanhtuanle.submission.mapper.SubmissionMapper;
import vn.thanhtuanle.submission.problem.JudgeSpec;
import vn.thanhtuanle.submission.problem.ProblemCatalog;
import vn.thanhtuanle.language.LanguageRepository;


import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class SubmissionService {

    private final SubmissionRepository submissionRepository;
    private final JudgeService judgeService;
    private final ProblemCatalog problemCatalog;
    private final LanguageRepository languageRepository;
    private final SubmissionMapper submissionMapper;
    private final OutboxWriter outboxWriter;
    private final SubmissionSseRegistry sseRegistry;
    private final SubmissionDetailAssembler detailAssembler;
    private final SubmissionRateLimiter submissionRateLimiter;
    private final SubmissionAdmission admission;
    private final CurrentUser currentUser;
    private final TransactionOperations transactions;
    private final PublicUserClient publicUserClient;
    private final CheckerLanguages checkerLanguages;

    /**
     * Not transactional as a whole: the gRPC call and the Redis cooldown must not hold a database connection while
     * they wait. Everything that can refuse the request comes first; only the row and its outbox message are one
     * transaction. A submit that fails after reserving its queue slot gives it back, and one whose transaction fails
     * also gives back the cooldown it armed: no submission exists for either.
     */
    public SubmissionResponseDto submit(SubmissionRequestDto req) {
        log.info("Start submission for problem: {}", req.getProblemSlug());
        judgeService.validate(req.getSourceCode(), req.getLanguageIdentifier());

        // A full queue refuses first: no gRPC call, no cooldown armed.
        admission.admit(1);
        UUID cooledDown = null;
        try {
            // Resolved first — limits, the bundle version and the contest included — so neither an unknown problem,
            // one that cannot be judged, nor a contest that is not running burns the cooldown below.
            // The submitter's id is a claim of the token: cheap, and a contest that requires registration needs it.
            UUID userId = currentUser.id();
            JudgeSpec spec = problemCatalog.judgeSpec(req.getProblemSlug(), mayEditProblems(), req.getContestSlug(),
                    userId);
            Language language = languageRepository.findByIdentifier(req.getLanguageIdentifier())
                    .filter(l -> !l.isDisabled())
                    .orElseThrow(() -> new ResourceNotFoundException("Language not found"));
            Language checkerLanguage = checkerLanguages.forSpec(spec);

            // Cooldown gate: sits after problem/language/user resolve so a 404 never burns it,
            // and before the row exists so a throttled submit leaves no trace.
            submissionRateLimiter.acquire(userId);
            cooledDown = userId;

            return transactions.execute(status -> persistAndQueue(req, spec, language, checkerLanguage, userId));
        } catch (RuntimeException | Error e) {
            admission.release(1);
            if (cooledDown != null) {
                submissionRateLimiter.release(cooledDown);
            }
            throw e;
        }
    }

    private SubmissionResponseDto persistAndQueue(SubmissionRequestDto req, JudgeSpec spec, Language language,
            Language checkerLanguage, UUID userId) {
        Submission submission = createPendingSubmission(req, spec, language, userId);
        submissionRepository.save(submission);
        MDC.put("submissionId", submission.getId().toString());
        try {
            SubmissionRequestedEvent event = judgeService.buildRequestedEvent(
                    submission.getId().toString(), submission.getSourceCode(), spec, language, 0, checkerLanguage);
            // Sent by the outbox relay once this transaction has committed — never for a rolled-back row.
            outboxWriter.append(KafkaTopics.SUBMISSION_REQUESTED, event.getSubmissionId(), event);
            log.info("Submission {} queued for judging", submission.getId());
            return submissionMapper.toDto(submission);
        } finally {
            MDC.remove("submissionId");
        }
    }

    private Submission createPendingSubmission(SubmissionRequestDto req, JudgeSpec spec, Language language,
            UUID userId) {
        return Submission.builder()
                .sourceCode(req.getSourceCode())
                .problemId(spec.problemId())
                .problemSlug(spec.problemSlug())
                .contestId(spec.contestId())
                .userId(userId)
                .language(language)
                .time(0)
                .memory(0L)
                .status(SubmissionResult.PENDING.getValue())
                .shareSubmission(req.getShareSubmission())
                .build();
    }

    /**
     * The admin search over every submission, newest first. The username is resolved to an id once; an unknown name
     * gives an empty page, and identity being down is a 503. Page usernames come from the (cached) profile lookup
     * and are null when identity cannot answer. Not transactional: identity is called before and after the page's
     * read, never inside a transaction, so a slow identity never holds a database connection.
     */
    public PageResponse<SubmissionListItemDto> search(SubmissionSearch q) {
        Pageable pageable = PageRequest.of(q.page(), PageSizes.cap(q.size()), Sort.by(Sort.Direction.DESC, "createdAt")
                .and(Sort.by(Sort.Direction.DESC, "id")));
        UUID userId = null;
        if (q.username() != null && !q.username().isBlank()) {
            try {
                userId = publicUserClient.byUsername(q.username().trim()).map(PublicUser::id).orElse(null);
            } catch (IdentityUnavailableException e) {
                throw new AppException(ErrorCode.IDENTITY_UNAVAILABLE);
            }
            if (userId == null) {
                return PageResponse.of(Page.empty(pageable));
            }
        }
        // The repository's own read-only transaction; the page comes with its languages (an entity graph), so it
        // maps after it.
        Page<Submission> found = submissionRepository.findAll(
                SubmissionSpecifications.matching(q.problemSlug(), userId, q.result(), q.from(), q.to()), pageable);
        // user_id is nullable (rows copied from the monolith): such a row is listed with no username.
        Map<UUID, PublicUser> users = publicUserClient.byIds(found.getContent().stream().map(Submission::getUserId)
                .filter(Objects::nonNull).collect(Collectors.toSet()));
        return PageResponse.of(found.map(s -> {
            PublicUser u = s.getUserId() == null ? null : users.get(s.getUserId());
            return new SubmissionListItemDto(s.getId(), s.getCreatedAt(), s.getUserId(), u == null ? null : u.username(),
                    s.getProblemSlug(), s.getLanguage().getName(), s.getStatus(), s.getCpuTime(), s.getMemory(),
                    s.getScore(), s.getMaxScore());
        }));
    }

    /**
     * Not transactional: the row is read with its language in the repository's own short read, and problem-service is
     * asked for the sample cases after it, so a slow problem-service never holds a database connection.
     */
    public SubmissionResponseDto getSubmissionById(String id) {
        log.info("Service to get submission by id: {}", id);
        Submission submission = submissionRepository.findWithLanguageById(UUID.fromString(id))
                .orElseThrow(() -> new ResourceNotFoundException("Submission not found with id: " + id));
        assertCanRead(submission, id);
        return submissionMapper.toDto(submission, detailAssembler.assemble(submission));
    }

    /**
     * Not transactional: each read below is the repository's own, and a replay asks problem-service for the sample
     * cases after the reads, so neither an open stream nor a slow problem-service holds a database connection.
     */
    public SseEmitter streamVerdict(String id) {
        // Load + authorize BEFORE subscribing: an unknown id must 404 identically to a denied
        // id (no existence oracle), and no emitter may ever be registered for a request that
        // fails either check (registering first would let a denied/unknown request evict a
        // legitimate owner's live emitter — an eviction DoS). This first read ONLY authorizes;
        // it is never the basis for the replay decision.
        UUID submissionId = UUID.fromString(id);
        Submission submission = submissionRepository.findById(submissionId)
                .orElseThrow(() -> new ResourceNotFoundException("Submission not found with id: " + id));
        assertCanRead(submission, id);

        // Now that the caller is authorized, register the emitter. The verdict may have landed
        // in the window between the read above and subscribe(): if the consumer's publish ran
        // before the emitter existed, the replay decision must come from a GENUINELY fresh
        // read. The scalar status query below always hits the database (see the warning on
        // findStatusById), so it sees the committed verdict. The replay payload is then a read
        // of its own: no transaction spans this method (and open-in-view is off), so it shares
        // no persistence context with the read above and returns the committed row, with its
        // language for mapping. Together with writers publishing only AFTER their commit
        // (VerdictPubSub.publishAfterCommit), this closes the race completely: a subscriber
        // either registers before the post-commit publish (receives it live) or re-reads after
        // the commit (sees terminal here and replays).
        SseEmitter emitter = sseRegistry.subscribe(id, currentUser.id());
        try {
            Integer freshStatus = submissionRepository.findStatusById(submissionId);
            if (freshStatus != null && SubmissionResult.isTerminal(freshStatus)) {
                submissionRepository.findWithLanguageById(submissionId).ifPresent(replay -> {
                    log.info("Submission {} already terminal (status={}) at subscribe, replaying verdict",
                            id, replay.getStatus());
                    sseRegistry.complete(id, submissionMapper.toDto(replay, detailAssembler.assemble(replay)));
                });
            } else if (freshStatus != null && freshStatus == SubmissionResult.JUDGING.getValue()) {
                // The worker's start may have been broadcast before this stream existed (JudgingPubSub): the
                // subscriber learns it is judging now rather than waiting for the first case or the verdict. The
                // cases already judged are not replayed; the ladder fills from the next ones and the verdict.
                sseRegistry.send(id, JudgingPubSub.EVENT_STARTED, Map.of("status", freshStatus));
            }
        } catch (RuntimeException | Error e) {
            // The handler fails, so Spring never starts the emitter and none of its callbacks fire: free its slot here.
            sseRegistry.onDone(id, emitter);
            throw e;
        }
        // Null (row gone) or non-terminal: no replay — the live post-commit publish or the
        // registry timeout takes it from here.
        return emitter;
    }

    @Transactional(readOnly = true)
    public PageResponse<SubmissionResponseDto> getSubmissionsByUser(String userId, int page, int size) {
        log.info("Service to get submissions by user_id: {}", userId);

        UUID requested = UUID.fromString(userId);
        if (!requested.equals(currentUser.id()) && !hasReadAnyAuthority()) {
            throw new ResourceNotFoundException("Submissions not found for user: " + userId);
        }

        Pageable pageable = PageRequest.of(page, PageSizes.cap(size));

        Page<Submission> submissionPage = submissionRepository.findByUserIdOrderByCreatedAtDesc(UUID.fromString(userId),
                pageable);

        log.info("Found {} submissions for user_id: {}", submissionPage.getTotalElements(), userId);
        return PageResponse.of(submissionPage.map(submissionMapper::toDto));
    }

    @Transactional(readOnly = true)
    public PageResponse<SubmissionResponseDto> getSubmissionsByUserAndProblem(String userId, String problemSlug,
            int page, int size) {
        log.info("Service to get submissions by user_id: {} and problem_slug: {}", userId, problemSlug);

        UUID requested = UUID.fromString(userId);
        if (!requested.equals(currentUser.id()) && !hasReadAnyAuthority()) {
            throw new ResourceNotFoundException("Submissions not found for user: " + userId);
        }

        Pageable pageable = PageRequest.of(page, PageSizes.cap(size));

        Page<Submission> submissionPage = submissionRepository
                .findByUserIdAndProblemSlugOrderByCreatedAtDesc(UUID.fromString(userId), problemSlug, pageable);

        log.info("Found {} submissions for user_id: {} and problem_slug: {}", submissionPage.getTotalElements(), userId,
                problemSlug);
        return PageResponse.of(submissionPage.map(submissionMapper::toDto));
    }

    /**
     * Owner-or-admin gate. Throws {@link ResourceNotFoundException} — deliberately a 404 rather
     * than a 403, so the response does not confirm that an id exists.
     */
    private void assertCanRead(Submission submission, String id) {
        UUID current = currentUser.id();
        boolean isOwner = current.equals(submission.getUserId());
        if (isOwner || hasReadAnyAuthority()) {
            return;
        }
        log.warn("User {} denied access to submission {}", current, id);
        throw new ResourceNotFoundException("Submission not found with id: " + id);
    }

    /** Holders of problem:update may try out a problem that is still INACTIVE. */
    private boolean mayEditProblems() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> Permissions.PROBLEM_UPDATE.equals(a.getAuthority()));
    }

    private boolean hasReadAnyAuthority() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> Permissions.SUBMISSION_READ_ANY.equals(a.getAuthority()));
    }
}

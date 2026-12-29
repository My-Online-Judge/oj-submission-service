package vn.thanhtuanle.similarity;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import vn.thanhtuanle.common.exception.ErrorCode;
import vn.thanhtuanle.oj.common.identity.PublicUser;
import vn.thanhtuanle.oj.common.identity.PublicUserClient;
import vn.thanhtuanle.oj.common.web.error.AppException;
import vn.thanhtuanle.similarity.AcceptedSourceRepository.AcceptedSource;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Compares the accepted solutions of one contest problem with each other. Nothing is stored. */
@Service
@RequiredArgsConstructor
@Slf4j
public class SimilarityService {

    static final int MAX_SOURCES = 1000;
    static final int MAX_PAIRS = 50;
    static final int MIN_PERCENT = 60;

    private record Candidate(AcceptedSource source, String family, Fingerprint fingerprint) {
    }

    private record Match(int percent, AcceptedSource left, AcceptedSource right) {
    }

    private final AcceptedSourceRepository sources;
    private final PublicUserClient publicUsers;

    /** One report at a time in this instance: a full one keeps a core busy, and submissions need it more. */
    private final Semaphore running = new Semaphore(1);

    public SimilarityReport compare(UUID contestId, String problemSlug) {
        if (!running.tryAcquire()) {
            throw new AppException(ErrorCode.SIMILARITY_BUSY);
        }
        try {
            return report(contestId, problemSlug);
        } finally {
            running.release();
        }
    }

    private SimilarityReport report(UUID contestId, String problemSlug) {
        List<AcceptedSource> found = sources.lastAccepted(contestId, problemSlug, MAX_SOURCES + 1);
        List<AcceptedSource> read = found.subList(0, Math.min(found.size(), MAX_SOURCES));
        List<Candidate> candidates = new ArrayList<>();
        for (AcceptedSource source : read) {
            int[] tokens = CodeTokens.of(source.code(), source.extension());
            if (tokens.length >= Fingerprint.MIN_TOKENS) {
                candidates.add(new Candidate(source, family(source.extension()), Fingerprint.of(tokens)));
            }
        }
        List<Match> matches = matches(candidates);
        log.info("Compared {} solutions of {} in contest {}: {} pairs", candidates.size(), problemSlug, contestId,
                matches.size());
        return new SimilarityReport(candidates.size(), read.size() - candidates.size(), found.size() > MAX_SOURCES,
                named(matches));
    }

    /** The most alike pairs of one language family, each at least {@link #MIN_PERCENT}. */
    private static List<Match> matches(List<Candidate> candidates) {
        List<Match> matches = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            Candidate left = candidates.get(i);
            for (Candidate right : candidates.subList(i + 1, candidates.size())) {
                if (left.family().equals(right.family())) {
                    int percent = left.fingerprint().percentSharedWith(right.fingerprint());
                    if (percent >= MIN_PERCENT) {
                        matches.add(new Match(percent, left.source(), right.source()));
                    }
                }
            }
        }
        return matches.stream().sorted(Comparator.comparingInt(Match::percent).reversed()).limit(MAX_PAIRS).toList();
    }

    /** C compiles as C++ almost unchanged, so the two are compared with each other. */
    private static String family(String extension) {
        return extension.equals("cpp") ? "c" : extension;
    }

    private List<SimilarityReport.Pair> named(List<Match> matches) {
        if (matches.isEmpty()) {
            return List.of();
        }
        Set<UUID> ids = matches.stream().flatMap(m -> Stream.of(m.left().userId(), m.right().userId()))
                .collect(Collectors.toSet());
        Map<UUID, PublicUser> users = publicUsers.byIds(ids);
        return matches.stream()
                .map(m -> new SimilarityReport.Pair(m.percent(), side(m.left(), users), side(m.right(), users)))
                .toList();
    }

    private static SimilarityReport.Side side(AcceptedSource source, Map<UUID, PublicUser> users) {
        PublicUser user = users.get(source.userId());
        return new SimilarityReport.Side(source.submissionId(), source.userId(),
                user == null ? null : user.username(), source.language());
    }
}

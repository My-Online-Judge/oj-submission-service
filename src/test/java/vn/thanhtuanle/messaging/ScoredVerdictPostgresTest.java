package vn.thanhtuanle.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.support.JacksonUtils;
import org.springframework.transaction.support.TransactionOperations;
import vn.thanhtuanle.common.enums.SubmissionResult;
import vn.thanhtuanle.messaging.event.SubmissionJudgedEvent;
import vn.thanhtuanle.submission.SubmissionRepository;
import vn.thanhtuanle.submission.SubmissionSearch;
import vn.thanhtuanle.submission.SubmissionService;
import vn.thanhtuanle.submission.dto.SubmissionResponseDto;
import vn.thanhtuanle.submission.mapper.SubmissionMapper;
import vn.thanhtuanle.support.PostgresTest;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** A verdict of a problem with points: the worker's record, as the Kafka deserializer reads it, down to the row. */
class ScoredVerdictPostgresTest extends PostgresTest {

    // Seeded by V2.
    private static final UUID C_LANGUAGE_ID = UUID.fromString("8eb51c84-2d03-4f86-92c3-1f31a671ff12");
    private static final int JUDGING = SubmissionResult.JUDGING.getValue();
    private static final int PARTIAL = SubmissionResult.PARTIALLY_ACCEPTED.getValue();
    private static final String SCORED_CASES = """
            [{"test_case": "1", "error": 0, "result": 0, "points": 40, "subtask": null},
             {"test_case": "2", "error": 0, "result": 1, "points": 60, "subtask": 1}]""";

    private final ObjectMapper kafkaMapper = JacksonUtils.enhancedObjectMapper();
    private final String slug = "scored-" + UUID.randomUUID();

    @Autowired JudgeResultConsumer judgeResults;
    @Autowired SubmissionRepository repository;
    @Autowired SubmissionService service;
    @Autowired SubmissionMapper mapper;
    @Autowired TransactionOperations transactions;
    @Autowired JdbcTemplate jdbc;

    private UUID insertSubmission(int rejudgeCount) {
        UUID id = UUID.randomUUID();
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("INSERT INTO t_submissions (id, status, \"time\", rejudge_count, created_at, updated_at, "
                        + "language_id, problem_id, problem_slug, user_id) VALUES (?, ?, 0, ?, ?, ?, ?, ?, ?, ?)",
                id, JUDGING, rejudgeCount, now, now, C_LANGUAGE_ID, UUID.randomUUID(), slug, UUID.randomUUID());
        return id;
    }

    private void judged(UUID id, int status, Integer score, Integer maxScore, String cases, int generation)
            throws JsonProcessingException {
        judgeResults.onJudged(kafkaMapper.readValue("""
                {"submissionId": "%s", "status": %d, "result": 1, "cpu_time": 1, "real_time": 1, "memory": 1,
                 "error_message": null, "score": %s, "maxScore": %s, "details": %s, "rejudgeCount": %d}
                """.formatted(id, status, score, maxScore, cases, generation), SubmissionJudgedEvent.class));
    }

    private List<Integer> scoreOf(UUID id) {
        return jdbc.queryForObject("SELECT score, max_score FROM t_submissions WHERE id = ?",
                (row, n) -> Arrays.asList(row.getObject(1, Integer.class), row.getObject(2, Integer.class)), id);
    }

    @Test
    void aPartialVerdictIsStoredAndShownWithItsScore() throws Exception {
        UUID id = insertSubmission(0);

        judged(id, PARTIAL, 40, 100, SCORED_CASES, 0);

        SubmissionResponseDto shown = mapper.toDto(repository.findWithLanguageById(id).orElseThrow());
        assertThat(shown.getStatus()).isEqualTo(PARTIAL);
        assertThat(shown.getScore()).isEqualTo(40);
        assertThat(shown.getMaxScore()).isEqualTo(100);
        assertThat(repository.findById(id).orElseThrow().getDetails())
                .extracting("testCase", "points", "subtask")
                .containsExactly(tuple("1", 40, null),
                        tuple("2", 60, 1));
        assertThat(service.search(new SubmissionSearch(slug, null, null, null, null, 0, 20)).getData())
                .singleElement().satisfies(row -> {
                    assertThat(row.score()).isEqualTo(40);
                    assertThat(row.maxScore()).isEqualTo(100);
                });
    }

    @Test
    void aZeroScoreIsStoredAsZeroNotAsMissing() throws Exception {
        UUID id = insertSubmission(0);

        judged(id, SubmissionResult.WRONG_ANSWER.getValue(), 0, 100, SCORED_CASES, 0);

        assertThat(scoreOf(id)).containsExactly(0, 100);
    }

    @Test
    void aVerdictWithoutPointsStoresNoScoreAndNoNewKeyInItsDetails() throws Exception {
        UUID id = insertSubmission(0);

        judged(id, 0, null, null, "[{\"test_case\": \"1\", \"error\": 0, \"result\": 0}]", 0);

        assertThat(scoreOf(id)).containsExactly(null, null);
        // The version before V13 fails on an unknown key in the stored details: an unscored one must stay readable.
        assertThat(jdbc.queryForObject("SELECT details::text FROM t_submissions WHERE id = ?", String.class, id))
                .contains("test_case").doesNotContain("points").doesNotContain("subtask");
    }

    @Test
    void aStatusThatCannotBeStoredKeepsNoScore() throws Exception {
        UUID id = insertSubmission(0);

        judged(id, 42, 40, 100, SCORED_CASES, 0);

        assertThat(repository.findStatusById(id)).isEqualTo(SubmissionResult.SYSTEM_ERROR.getValue());
        assertThat(scoreOf(id)).containsExactly(null, null);
    }

    @Test
    void aRejudgeClearsTheScoreAndALateVerdictDoesNotBringItBack() throws Exception {
        UUID id = insertSubmission(0);
        judged(id, PARTIAL, 40, 100, SCORED_CASES, 0);

        transactions.execute(tx -> repository.resetForRejudge(id, LocalDateTime.now()));
        assertThat(scoreOf(id)).containsExactly(null, null);

        judged(id, PARTIAL, 40, 100, SCORED_CASES, 0);
        assertThat(scoreOf(id)).as("a verdict of the judging before the rejudge").containsExactly(null, null);

        judged(id, PARTIAL, 60, 100, SCORED_CASES, 1);
        assertThat(scoreOf(id)).containsExactly(60, 100);
    }
}

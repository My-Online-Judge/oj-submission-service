package vn.thanhtuanle;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * submission-db is built by Flyway alone: V1 (the four live tables) + V2 (the languages) + V3 (what the sandbox can
 * judge of them) + V4 (the judging start, the rejudge count and the indexes the reconcile job and rejudge read) + V5
 * (the contest a submission was made in). The context starting at all proves Hibernate's ddl-auto=validate accepts them
 * for every entity; the assertions pin what the monolith's migration tests used to guard (a required problem_slug, an error_message that
 * holds a compiler's full output).
 *
 * <p>Its container stops with the class, so the context is not kept for later tests: a cached context would go on
 * running OjMetrics' scheduled queue-depth refresh against the stopped database.
 */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
class SubmissionSchemaTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    @DynamicPropertySource
    static void submissionDb(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> "true");
    }

    // Seeded by V2.
    private static final String C_LANGUAGE_ID = "8eb51c84-2d03-4f86-92c3-1f31a671ff12";

    @Autowired JdbcTemplate jdbc;

    private void insertSubmission(String slugOrNull, String errorMessage) {
        jdbc.update("INSERT INTO t_submissions (id, status, \"time\", created_at, updated_at, language_id, problem_id, "
                        + "problem_slug, user_id, error_message) VALUES (?, -2, 0, now(), now(), ?, ?, ?, ?, ?)",
                UUID.randomUUID(), UUID.fromString(C_LANGUAGE_ID), UUID.randomUUID(), slugOrNull, UUID.randomUUID(),
                errorMessage);
    }

    @Test
    void submissionDbHoldsItsTablesAndTheLanguages() {
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                String.class)).containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11",
                "12", "13");
        assertThat(jdbc.queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' "
                + "ORDER BY table_name", String.class))
                .containsExactly("flyway_schema_history", "t_admin_audit", "t_judge_servers", "t_languages", "t_outbox",
                        "t_submissions");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM t_languages", Integer.class)).isEqualTo(8);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM t_languages WHERE is_disabled", Integer.class)).isZero();
        assertThat(jdbc.queryForMap("SELECT compile_command, exe_name FROM t_languages WHERE identifier = 'python3'"))
                .containsEntry("exe_name", "solution.pyc")
                .containsEntry("compile_command",
                        "/usr/bin/python3 -c __import__('py_compile').compile('{src_path}',cfile='{exe_path}',doraise=True)");
    }

    @Test
    void aSubmissionNamesItsProblemAndKeepsAFullCompilerOutput() {
        insertSubmission("two-sum", "x".repeat(5_000));

        assertThat(jdbc.queryForObject("SELECT length(error_message) FROM t_submissions WHERE problem_slug = 'two-sum'",
                Integer.class)).isEqualTo(5_000);
        assertThatThrownBy(() -> insertSubmission(null, null))
                .hasMessageContaining("problem_slug");
    }

    @Test
    void onlyLanguagesTheSandboxCanJudgeAreOffered_withLimitsTheyCompileWithin() {
        assertThat(jdbc.queryForList("SELECT identifier FROM t_languages WHERE NOT is_disabled ORDER BY identifier",
                String.class)).containsExactly("c", "cpp", "go", "java", "javascript", "php", "python2", "python3");
        assertThat(jdbc.queryForMap("SELECT seccomp_rule, compile_max_memory FROM t_languages WHERE identifier = 'cpp'"))
                .containsEntry("seccomp_rule", "c_cpp").containsEntry("compile_max_memory", 1073741824L);
        assertThat(jdbc.queryForObject("SELECT compile_max_memory FROM t_languages WHERE identifier = 'go'", Long.class))
                .isEqualTo(-1L);
    }

    @Test
    void v4AddsTheJudgingColumnsAndIndexes() {
        assertThat(jdbc.queryForMap("SELECT data_type, is_nullable FROM information_schema.columns "
                + "WHERE table_name = 't_submissions' AND column_name = 'judging_started_at'"))
                .containsEntry("data_type", "timestamp without time zone").containsEntry("is_nullable", "YES");
        assertThat(jdbc.queryForMap("SELECT data_type, is_nullable, column_default FROM information_schema.columns "
                + "WHERE table_name = 't_submissions' AND column_name = 'rejudge_count'"))
                .containsEntry("data_type", "integer").containsEntry("is_nullable", "NO")
                .containsEntry("column_default", "0");

        assertThat(jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE indexname = 'ix_submissions_unfinished'",
                String.class))
                .contains("ON public.t_submissions USING btree (created_at)")
                .contains("WHERE (status = ANY (ARRAY[6, 7]))");
        assertThat(jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE indexname = 'ix_outbox_topic_key'",
                String.class))
                .endsWith("ON public.t_outbox USING btree (topic, message_key)");
    }

    @Test
    void v5AddsTheContestOfASubmission() {
        assertThat(jdbc.queryForMap("SELECT data_type, is_nullable FROM information_schema.columns "
                + "WHERE table_name = 't_submissions' AND column_name = 'contest_id'"))
                .containsEntry("data_type", "uuid").containsEntry("is_nullable", "YES");
        assertThat(jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE indexname = 'ix_submissions_contest_user'",
                String.class))
                .contains("ON public.t_submissions USING btree (contest_id, user_id)")
                .contains("WHERE (contest_id IS NOT NULL)");
    }

    @Test
    void javaRunsUnderTheSecurityManagerAndTheMountedPolicy() {
        assertThat(jdbc.queryForObject("SELECT run_command FROM t_languages WHERE identifier = 'java'", String.class))
                .as("no seccomp rule fits the JVM, so this is what stops a Java program starting processes")
                .contains("-Djava.security.manager")
                .contains("-Djava.security.policy==/opt/oj/java.policy")
                .endsWith(" Main");
    }
}

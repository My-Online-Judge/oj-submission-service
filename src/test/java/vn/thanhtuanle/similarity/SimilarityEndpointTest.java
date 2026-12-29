package vn.thanhtuanle.similarity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.thanhtuanle.oj.common.identity.PublicUser;
import vn.thanhtuanle.oj.common.identity.PublicUserClient;
import vn.thanhtuanle.oj.common.security.OjJwtDecoders;
import vn.thanhtuanle.support.PostgresTest;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class SimilarityEndpointTest extends PostgresTest {

    private static final int AC = 0;
    private static final int WA = -1;
    private static final String CODE = """
            int main() {
                int n, best = 0; scanf("%d", &n);
                for (int i = 0; i < n; i++) { int x; scanf("%d", &x); if (x > best) best = x; }
                printf("%d", best); return 0;
            }
            """;
    private static final String OTHER = """
            while (cin >> s) { m[s]++; } auto p = m.begin();
            do { cout << p->first << p->second; ++p; } while (p != m.end()); switch (k) { case 1: break; default: go(); }
            """;

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean PublicUserClient users;

    private final UUID contest = UUID.randomUUID();
    private final String slug = "sim-" + contest;
    private int minute;

    @BeforeEach
    void nobodyHasAName() {
        when(users.byIds(any())).thenReturn(Map.of());
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM t_submissions WHERE problem_slug = ?", slug);
    }

    private UUID submit(UUID user, UUID inContest, int status, String identifier, String code) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO t_submissions (id, user_id, contest_id, problem_id, problem_slug, language_id, status, time,
                                           source_code, created_at, updated_at)
                SELECT ?, ?, ?, ?, ?, l.id, ?, 0, ?, now() + ? * interval '1 minute', now()
                FROM t_languages l WHERE l.identifier = ?""",
                id, user, inContest, contest, slug, status, code, minute++, identifier);
        return id;
    }

    private static RequestPostProcessor admin(String... authorities) {
        return jwt().jwt(t -> t.claim(OjJwtDecoders.UID_CLAIM, UUID.randomUUID().toString()))
                .authorities(AuthorityUtils.createAuthorityList(authorities));
    }

    private ResultActions compare() throws Exception {
        return mvc.perform(get("/api/v1/submissions/similarity").param("contestId", contest.toString())
                .param("problemSlug", slug).with(admin("submission:read_any")));
    }

    @Test
    void theLastAcceptedSubmissionOfEachContestantIsCompared() throws Exception {
        UUID alice = UUID.randomUUID(), bob = UUID.randomUUID();
        submit(alice, contest, AC, "cpp", CODE);
        submit(alice, contest, AC, "cpp", CODE);
        submit(alice, contest, WA, "cpp", OTHER);
        submit(bob, contest, AC, "cpp", OTHER);
        UUID bobs = submit(bob, contest, AC, "c", CODE.replace("best", "z"));
        submit(UUID.randomUUID(), contest, WA, "cpp", CODE);
        submit(UUID.randomUUID(), null, AC, "cpp", CODE);
        submit(UUID.randomUUID(), contest, AC, "python3", CODE);
        submit(UUID.randomUUID(), contest, AC, "cpp", "int main(){}");
        when(users.byIds(any())).thenReturn(Map.of(bob, new PublicUser(bob, "bob", "Bob", null, null)));

        compare().andExpect(status().isOk())
                .andExpect(jsonPath("$.data.compared").value(3))
                .andExpect(jsonPath("$.data.tooShort").value(1))
                .andExpect(jsonPath("$.data.truncated").value(false))
                .andExpect(jsonPath("$.data.pairs.length()").value(1))
                .andExpect(jsonPath("$.data.pairs[0].percent").value(100))
                .andExpect(jsonPath("$.data.pairs[0].left.submissionId").value(bobs.toString()))
                .andExpect(jsonPath("$.data.pairs[0].left.username").value("bob"))
                .andExpect(jsonPath("$.data.pairs[0].right.userId").value(alice.toString()))
                .andExpect(jsonPath("$.data.pairs[0].right.username").isEmpty());
    }

    @Test
    void aLoneContestantOrNoneGivesAnEmptyReport() throws Exception {
        compare().andExpect(status().isOk()).andExpect(jsonPath("$.data.compared").value(0))
                .andExpect(jsonPath("$.data.pairs").isEmpty());
        submit(UUID.randomUUID(), contest, AC, "cpp", CODE);
        compare().andExpect(jsonPath("$.data.compared").value(1)).andExpect(jsonPath("$.data.pairs").isEmpty());
    }

    @Test
    void aThousandLongCopiesAreComparedInTimeAndCapped() throws Exception {
        String longest = CODE.repeat(10_240 / CODE.length());
        for (int i = 0; i < SimilarityService.MAX_SOURCES + 1; i++) {
            submit(UUID.randomUUID(), contest, AC, "cpp", longest);
        }
        long from = System.nanoTime();
        compare().andExpect(status().isOk())
                .andExpect(jsonPath("$.data.compared").value(SimilarityService.MAX_SOURCES))
                .andExpect(jsonPath("$.data.truncated").value(true))
                .andExpect(jsonPath("$.data.pairs.length()").value(SimilarityService.MAX_PAIRS));
        assertThat(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - from)).isLessThan(30);
    }

    @Test
    void onlyAReaderOfEverySubmissionMayRunIt() throws Exception {
        mvc.perform(get("/api/v1/submissions/similarity").param("contestId", contest.toString())
                .param("problemSlug", slug)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/submissions/similarity").param("contestId", contest.toString())
                .param("problemSlug", slug).with(admin("contest:update"))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/submissions/similarity").param("contestId", "x").param("problemSlug", slug)
                .with(admin("submission:read_any"))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/submissions/similarity").with(admin("submission:read_any")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aSecondCheckWaitsItsTurn() throws Exception {
        submit(UUID.randomUUID(), contest, AC, "cpp", CODE);
        submit(UUID.randomUUID(), contest, AC, "cpp", CODE);
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch leave = new CountDownLatch(1);
        when(users.byIds(any())).thenAnswer(call -> {
            inside.countDown();
            leave.await(20, TimeUnit.SECONDS);
            return Map.of();
        });
        CompletableFuture<Integer> first = CompletableFuture.supplyAsync(() -> {
            try {
                return compare().andReturn().getResponse().getStatus();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue();
        compare().andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("SIMILARITY_BUSY"));
        leave.countDown();
        assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(200);
        when(users.byIds(any())).thenReturn(Map.of());
        compare().andExpect(status().isOk());
    }
}

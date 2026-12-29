package vn.thanhtuanle.similarity;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
class AcceptedSourceRepository {

    record AcceptedSource(UUID submissionId, UUID userId, String language, String extension, String code) {
    }

    private final NamedParameterJdbcTemplate jdbc;

    /**
     * Each contestant's last accepted (status 0) submission to the problem in the contest, the newest first. The
     * extension is that of the source file's name: the languages' own column for it is NULL for C++.
     */
    List<AcceptedSource> lastAccepted(UUID contestId, String problemSlug, int limit) {
        return jdbc.query("""
                SELECT s.id, s.user_id, s.source_code, l.name,
                       coalesce(substring(l.src_name from '[^.]+$'), '') AS extension
                FROM (
                    SELECT DISTINCT ON (user_id) id, user_id, language_id, source_code, created_at
                    FROM t_submissions
                    WHERE contest_id = :contestId AND problem_slug = :problemSlug AND status = 0
                      AND source_code IS NOT NULL
                    ORDER BY user_id, created_at DESC, id DESC
                ) s
                JOIN t_languages l ON l.id = s.language_id
                ORDER BY s.created_at DESC, s.id
                LIMIT :limit""",
                Map.of("contestId", contestId, "problemSlug", problemSlug, "limit", limit),
                (rs, i) -> new AcceptedSource(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
                        rs.getString("name"), rs.getString("extension"), rs.getString("source_code")));
    }
}

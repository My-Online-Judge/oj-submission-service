package vn.thanhtuanle.similarity;

import java.util.List;
import java.util.UUID;

/**
 * The most alike accepted solutions of one contest problem: a hint to look at, never proof. {@code compared} solutions
 * were compared; {@code tooShort} were left out because short solutions are always alike. {@code truncated}: there were
 * more solutions than one report takes, and only the newest were read.
 */
public record SimilarityReport(int compared, int tooShort, boolean truncated, List<Pair> pairs) {

    /** {@code percent}: how much of their structure the two share. */
    public record Pair(int percent, Side left, Side right) {
    }

    /** {@code username} is null when identity does not know the user or is down. */
    public record Side(UUID submissionId, UUID userId, String username, String language) {
    }
}

package vn.thanhtuanle.similarity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class FingerprintTest {

    private static final String READ = """
            int readAll(int n, long long *a) {
                for (int i = 0; i < n; i++) { scanf("%lld", &a[i]); }
                return n;
            }
            """;
    private static final String SUM = """
            long long best(int n, long long *a) {
                long long sum = 0, top = -1;
                for (int i = 0; i < n; i++) {
                    sum = sum + a[i];
                    if (sum > top) top = sum; else if (sum < 0) sum = 0;
                }
                return top;
            }
            """;
    private static final String MAIN = """
            int main() { int n; scanf("%d", &n); static long long a[100000];
                readAll(n, a); printf("%lld\\n", best(n, a)); return 0; }
            """;
    private static final String OTHER = """
            #include <bits/stdc++.h>
            using namespace std;
            int main() {
                map<string, vector<int>> seen; string line;
                while (getline(cin, line)) { seen[line].push_back(line.size()); }
                auto it = seen.begin();
                do { cout << it->first << ' ' << it->second.size() << endl; ++it; } while (it != seen.end());
                switch (seen.size()) { case 0: return 1; default: break; }
            }
            """;

    private static int percent(String a, String b, String extension) {
        return Fingerprint.of(CodeTokens.of(a, extension)).percentSharedWith(Fingerprint.of(CodeTokens.of(b, extension)));
    }

    @Test
    void namesCommentsNumbersAndLayoutDoNotHideACopy() {
        String copy = "// my own work\n" + (READ + SUM + MAIN).replace("sum", "total_1").replace("top", "kq")
                .replace("100000", "200005").replace("readAll", "nhap").replace("    ", "\t").replace("{ ", "{ /* x */\n");

        assertThat(percent(READ + SUM + MAIN, copy, "c")).isEqualTo(100);
    }

    @Test
    void movingFunctionsAroundKeepsMostOfIt() {
        assertThat(percent(READ + SUM + MAIN, SUM + READ + MAIN, "cpp")).isGreaterThan(80);
    }

    @Test
    void anotherSolutionIsFarBelowTheThreshold() {
        assertThat(percent(READ + SUM + MAIN, OTHER, "cpp")).isLessThan(SimilarityService.MIN_PERCENT / 2);
    }

    @Test
    void eachLanguageHasItsOwnComments() {
        assertThat(CodeTokens.of("a // b\nc", "py")).hasSize(5);        // a, two slashes, b, c
        assertThat(CodeTokens.of("a # b\nc", "py")).hasSize(2);
        assertThat(CodeTokens.of("a # b\nc", "php")).hasSize(2);
        assertThat(CodeTokens.of("#include <x>", "c")).hasSize(5);
        assertThat(CodeTokens.of("a /* b\n c */ d", "java")).hasSize(2);
        assertThat(CodeTokens.of("x = \"\"\"a\n# b\"\"\"", "py")).hasSize(3);
    }

    @Test
    void aStringLeftOpenEndsWithItsLine() {
        assertThat(CodeTokens.of("a \"b c\nd", "c")).hasSize(3);
        assertThat(CodeTokens.of("a `b\nc` d", "js")).hasSize(3);
        assertThat(CodeTokens.of("\"\\", "c")).hasSize(1);
        assertThat(CodeTokens.of("", "c")).isEmpty();
    }

    /** The longest source a submission may hold, of what slows a careless scanner down. */
    @ParameterizedTest
    @ValueSource(strings = {"\"", "'", "`", "/*", "/", "\"\"\"", "\\", "\"\\", "a", "(", "#", "\n", "1", "/*/", "é"})
    void hostileTextTakesNoTime(String unit) {
        String text = unit.repeat(10_240 / unit.length());
        assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
            for (String extension : List.of("c", "py", "php", "js")) {
                int[] tokens = CodeTokens.of(text, extension);
                if (tokens.length >= Fingerprint.MIN_TOKENS) {
                    Fingerprint.of(tokens);
                }
            }
        });
    }
}

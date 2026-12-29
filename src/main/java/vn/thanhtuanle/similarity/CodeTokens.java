package vn.thanhtuanle.similarity;

import java.util.Arrays;
import java.util.Set;

/**
 * A source as the tokens that carry its structure, in one pass over the text whatever is in it: comments and white
 * space are dropped, every name reads the same, and so does every number and every string. Renaming, commenting and
 * reformatting therefore change nothing.
 */
final class CodeTokens {

    /** What a run of tokens is told apart by; any other name is just a name. One list serves every language. */
    private static final Set<String> KEYWORDS = Set.of("if", "else", "elif", "for", "foreach", "while", "do", "switch",
            "case", "default", "break", "continue", "return", "goto", "try", "catch", "except", "finally", "throw",
            "raise", "class", "struct", "interface", "enum", "union", "new", "delete", "def", "func", "function",
            "lambda", "yield", "import", "include", "using", "from", "in", "and", "or", "not", "static", "const", "var",
            "let", "auto", "void", "int", "long", "double", "float", "char", "bool", "boolean", "string", "true",
            "false", "null", "None", "True", "False", "range", "defer", "go", "select", "chan", "map", "with", "as",
            "echo");

    private static final int NAME = 1;
    private static final int NUMBER = 2;
    private static final int STRING = 3;

    private final String text;
    private final String extension;
    private int at;
    private int[] tokens = new int[256];
    private int size;

    private CodeTokens(String text, String extension) {
        this.text = text;
        this.extension = extension;
    }

    /** @param extension the language's file extension, which decides what starts a comment */
    static int[] of(String text, String extension) {
        CodeTokens scanner = new CodeTokens(text, extension);
        scanner.scan();
        return Arrays.copyOf(scanner.tokens, scanner.size);
    }

    private void scan() {
        while (at < text.length()) {
            char c = text.charAt(at);
            if (Character.isWhitespace(c)) {
                at++;
            } else if (startsLineComment()) {
                skipTo("\n");
            } else if (!isPython() && text.startsWith("/*", at)) {
                at += 2;
                skipTo("*/");
            } else if (c == '"' || c == '\'' || c == '`') {
                skipString(c);
                add(STRING);
            } else if (Character.isDigit(c)) {
                skipWord();
                add(NUMBER);
            } else if (Character.isJavaIdentifierStart(c)) {
                int from = at;
                skipWord();
                String word = text.substring(from, at);
                add(KEYWORDS.contains(word) ? word.hashCode() : NAME);
            } else {
                add(c << 8); // clear of the three kinds above
                at++;
            }
        }
    }

    /** {@code //} divides in Python, and {@code #} starts a directive in C and C++. */
    private boolean startsLineComment() {
        return isPython() ? text.charAt(at) == '#'
                : text.startsWith("//", at) || (extension.equals("php") && text.charAt(at) == '#');
    }

    private boolean isPython() {
        return extension.equals("py");
    }

    private void skipTo(String end) {
        int found = text.indexOf(end, at);
        at = found < 0 ? text.length() : found + end.length();
    }

    /** A quoted string ends with its line even when nothing closes it; triple quotes and backquotes span lines. */
    private void skipString(char quote) {
        String triple = String.valueOf(quote).repeat(3);
        if (quote != '`' && text.startsWith(triple, at)) {
            at += 3;
            skipTo(triple);
            return;
        }
        at++;
        while (at < text.length()) {
            char c = text.charAt(at++);
            if (c == quote || (c == '\n' && quote != '`')) {
                return;
            }
            if (c == '\\') {
                at++;
            }
        }
        at = text.length(); // a backslash may have stepped past the end
    }

    private void skipWord() {
        do {
            at++;
        } while (at < text.length() && Character.isJavaIdentifierPart(text.charAt(at)));
    }

    private void add(int token) {
        if (size == tokens.length) {
            tokens = Arrays.copyOf(tokens, size * 2);
        }
        tokens[size++] = token;
    }
}

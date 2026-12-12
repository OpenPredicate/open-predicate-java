package tech.openpredicate.jpa;

import java.util.regex.Pattern;

/** §5.5 patterns, matched in Java: for enum attributes, whose constants are known in advance. */
final class Likes {

    private Likes() {}

    /** {@code pattern} as a whole-value regular expression. The validator has rejected malformed escapes. */
    static Pattern regex(String pattern, boolean fold) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < pattern.length(); ) {
            int ch = pattern.codePointAt(i);
            i += Character.charCount(ch);
            if (ch == '\\' && i < pattern.length()) {
                ch = pattern.codePointAt(i);
                i += Character.charCount(ch);
                out.append(Pattern.quote(new String(Character.toChars(ch))));
            } else if (ch == '%') {
                out.append(".*");
            } else if (ch == '_') {
                out.append('.');
            } else {
                out.append(Pattern.quote(new String(Character.toChars(ch))));
            }
        }
        int flags = Pattern.DOTALL | (fold ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0);
        return Pattern.compile(out.toString(), flags);
    }
}

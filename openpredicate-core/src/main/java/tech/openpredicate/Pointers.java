package tech.openpredicate;

import java.util.List;

/** RFC 6901 JSON Pointers. */
public final class Pointers {

    private Pointers() {}

    /** One reference token. */
    public static String escape(Object token) {
        return String.valueOf(token).replace("~", "~0").replace("/", "~1");
    }

    /** {@code prefix} followed by one {@code /token} per element of {@code path}. */
    public static String of(String prefix, List<?> path) {
        StringBuilder out = new StringBuilder(prefix);
        for (Object token : path) {
            out.append('/').append(escape(token));
        }
        return out.toString();
    }
}

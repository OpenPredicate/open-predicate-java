package tech.openpredicate.jpa;

import java.util.ArrayList;
import java.util.List;

/**
 * Field paths, SPEC.md §3.2. A path is a list of segments: a {@link String} is a key, which only
 * an object answers, and an {@link Integer} is an index, which only an array answers (§3.4).
 */
final class Paths {

    private Paths() {}

    /**
     * The segments of {@code path}. {@code \.}, {@code \[}, {@code \]} and {@code \\} are literal
     * characters, a leading {@code $$} is a literal {@code $}, and {@code [n]} is an index.
     *
     * @throws IllegalArgumentException if {@code path} is not a field path
     */
    static List<Object> parse(String path) {
        List<Object> segments = new ArrayList<>();
        StringBuilder key = new StringBuilder();
        boolean keyed = false; // whether the current key has begun, so that "a..b" is caught
        int i = 0;
        if (path.startsWith("$$")) {
            i = 1;
        } else if (path.startsWith("$")) {
            throw new IllegalArgumentException("\"" + path + "\" begins with $, which is reserved for operators (§3.3)");
        }
        while (i < path.length()) {
            char ch = path.charAt(i);
            if (ch == '\\') {
                if (i + 1 == path.length() || ".[]\\".indexOf(path.charAt(i + 1)) < 0) {
                    throw new IllegalArgumentException("\"" + path + "\": a \\ escapes only . [ ] or \\");
                }
                key.append(path.charAt(i + 1));
                keyed = true;
                i += 2;
            } else if (ch == '.') {
                if (!keyed && (segments.isEmpty() || !(segments.get(segments.size() - 1) instanceof Integer))) {
                    throw new IllegalArgumentException("\"" + path + "\" has an empty key");
                }
                if (keyed) {
                    segments.add(key.toString());
                }
                key.setLength(0);
                keyed = false;
                i++;
                if (i == path.length()) {
                    throw new IllegalArgumentException("\"" + path + "\" ends with a .");
                }
            } else if (ch == '[') {
                if (keyed) {
                    segments.add(key.toString());
                    key.setLength(0);
                    keyed = false;
                } else if (segments.isEmpty() || path.charAt(i - 1) == '.') {
                    throw new IllegalArgumentException("\"" + path + "\" has an index without a key");
                }
                int end = path.indexOf(']', i);
                String digits = end < 0 ? "" : path.substring(i + 1, end);
                if (digits.isEmpty() || !digits.chars().allMatch(c -> c >= '0' && c <= '9')) {
                    throw new IllegalArgumentException("\"" + path + "\" has a malformed index");
                }
                try {
                    segments.add(Integer.parseInt(digits));
                } catch (NumberFormatException tooLarge) {
                    throw new IllegalArgumentException("\"" + path + "\" has an index too large to address");
                }
                i = end + 1;
                if (i < path.length() && path.charAt(i) != '.' && path.charAt(i) != '[') {
                    throw new IllegalArgumentException("\"" + path + "\": an index is followed by . or [");
                }
            } else if (ch == ']') {
                throw new IllegalArgumentException("\"" + path + "\" has an unescaped ]");
            } else {
                key.append(ch);
                keyed = true;
                i++;
            }
        }
        if (keyed) {
            segments.add(key.toString());
        }
        if (segments.isEmpty()) {
            throw new IllegalArgumentException("an empty path");
        }
        return List.copyOf(segments);
    }

    /**
     * The allowlist form of a path (§3.5): its keys, escaped and joined with {@code .}; indexes
     * dropped, since exposing {@code items} exposes {@code items[0]}.
     */
    static String keyForm(List<Object> segments) {
        StringBuilder out = new StringBuilder();
        boolean first = true;
        for (Object segment : segments) {
            if (!(segment instanceof String key)) {
                continue;
            }
            if (!first) {
                out.append('.');
            }
            if (first && key.startsWith("$")) {
                out.append('$');
            }
            for (int i = 0; i < key.length(); i++) {
                char ch = key.charAt(i);
                if (".[]\\".indexOf(ch) >= 0) {
                    out.append('\\');
                }
                out.append(ch);
            }
            first = false;
        }
        return out.toString();
    }

    /** The keys of {@code segments}, in order, without indexes. */
    static List<String> keys(List<Object> segments) {
        List<String> out = new ArrayList<>();
        for (Object segment : segments) {
            if (segment instanceof String key) {
                out.add(key);
            }
        }
        return out;
    }

    static List<Object> concat(List<Object> a, List<Object> b) {
        List<Object> out = new ArrayList<>(a.size() + b.size());
        out.addAll(a);
        out.addAll(b);
        return List.copyOf(out);
    }

    static List<Object> append(List<Object> path, Object token) {
        List<Object> out = new ArrayList<>(path.size() + 1);
        out.addAll(path);
        out.add(token);
        return out;
    }
}

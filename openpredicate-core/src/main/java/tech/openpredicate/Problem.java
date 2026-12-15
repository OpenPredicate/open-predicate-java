package tech.openpredicate;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A rejected filter: one of the five §8 conditions, a JSON Pointer into the request body, and the
 * recovery members §8 recommends ({@code queryableFields} for {@code unknown-field},
 * {@code acceptedOperators} for {@code unsupported-operator}, {@code accepted} for
 * {@code invalid-operand}). The pointer is null for a problem with something outside the body,
 * such as a query parameter, which it then leaves out of {@link #toMap()}.
 */
public class Problem extends RuntimeException {

    private final Condition condition;
    private final String detail;
    private final String pointer;
    private final Map<String, Object> extra;

    public Problem(Condition condition, String detail, String pointer) {
        this(condition, detail, pointer, Map.of());
    }

    public Problem(Condition condition, String detail, String pointer, Map<String, Object> extra) {
        super(condition.slug() + ": " + detail);
        this.condition = condition;
        this.detail = detail;
        this.pointer = pointer;
        this.extra = Collections.unmodifiableMap(new LinkedHashMap<>(extra));
    }

    public Condition condition() {
        return condition;
    }

    public String detail() {
        return detail;
    }

    public String pointer() {
        return pointer;
    }

    public Map<String, Object> extra() {
        return extra;
    }

    /** The problem as RFC 9457 Problem Details, for {@code application/problem+json}. */
    public Map<String, Object> toMap() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", condition.type());
        out.put("title", condition.title());
        out.put("status", 400);
        out.put("detail", detail);
        if (pointer != null) {
            out.put("pointer", pointer);
        }
        out.putAll(extra);
        return out;
    }
}

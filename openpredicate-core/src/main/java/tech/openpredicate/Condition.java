package tech.openpredicate;

/** The five rejection conditions of SPEC.md §8. */
public enum Condition {
    MALFORMED_QUERY("malformed-query", "Malformed query"),
    UNKNOWN_FIELD("unknown-field", "Unknown field"),
    UNSUPPORTED_OPERATOR("unsupported-operator", "Unsupported operator"),
    INVALID_OPERAND("invalid-operand", "Invalid operand"),
    QUERY_TOO_COMPLEX("query-too-complex", "Query too complex");

    /** The base of every problem {@code type} URI. */
    public static final String PROBLEM_BASE = "https://openpredicate.tech/problems/";

    private final String slug;
    private final String title;

    Condition(String slug, String title) {
        this.slug = slug;
        this.title = title;
    }

    /** The condition's name in SPEC.md, for example {@code unknown-field}. */
    public String slug() {
        return slug;
    }

    public String title() {
        return title;
    }

    /** The RFC 9457 {@code type} URI. */
    public String type() {
        return PROBLEM_BASE + slug;
    }
}

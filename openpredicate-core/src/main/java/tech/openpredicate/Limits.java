package tech.openpredicate;

import tools.jackson.databind.JsonNode;

/** The §7 limits a validator enforces. */
public record Limits(int maxDepth, int maxClauses, int maxSetLength) {

    /** SPEC.md §7's example limits. */
    public static final Limits DEFAULTS = new Limits(10, 100, 1000);

    /** These limits, overridden by whatever a capability document's {@code limits} states. */
    public Limits with(JsonNode limits) {
        if (limits == null || !limits.isObject()) {
            return this;
        }
        return new Limits(
                limits.path("maxDepth").asInt(maxDepth),
                limits.path("maxClauses").asInt(maxClauses),
                limits.path("maxSetLength").asInt(maxSetLength));
    }
}

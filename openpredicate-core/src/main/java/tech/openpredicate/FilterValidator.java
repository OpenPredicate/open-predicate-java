package tech.openpredicate;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.path.NodePath;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Validates filters for one resource, in two stages, so that each rejection gets the right
 * SPEC.md §8 condition.
 *
 * <ol>
 *   <li>The published grammar. Whatever fails it is {@code malformed-query}: a misspelled
 *       operator, a wrong shape. The generated schema cannot tell {@code $eqq} from an operator it
 *       does not offer, since both are a {@code $} member it does not allow.
 *   <li>The §7 limits, before any work proportional to the filter.
 *   <li>The resource's generated filter schema. A disallowed {@code $} member is
 *       {@code unsupported-operator}, any other disallowed member {@code unknown-field}, and
 *       anything else {@code invalid-operand}.
 *   <li>The one §5.5 rule a schema cannot state: a {@code \} in a {@code $like} pattern escapes
 *       only {@code %}, {@code _} or {@code \}.
 * </ol>
 *
 * <p>Instances are immutable and thread-safe.
 */
public final class FilterValidator {

    private static final Set<String> LOGICAL = Set.of("$and", "$or", "$nor");
    private static final Set<String> SETS = Set.of("$in", "$nin", "$hasAll");
    private static final Pattern LIKE = Pattern.compile("^\\$n?i?like$");

    private final Schema grammar;
    private final Schema resource;
    private final Limits limits;
    private final List<String> profiles;
    private final List<String> fields;
    private final String prefix;

    private FilterValidator(Builder builder) {
        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
                b -> b.schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));
        this.grammar = registry.getSchema(Grammar.shared());
        this.resource = builder.filterSchema == null ? null : registry.getSchema(builder.filterSchema);
        JsonNode capabilities = builder.capabilities;
        Limits base = Limits.DEFAULTS.with(capabilities == null ? null : capabilities.get("limits"));
        this.limits = builder.limits != null ? builder.limits : base;
        this.profiles = new ArrayList<>();
        if (capabilities != null) {
            capabilities.path("profiles").forEach(p -> profiles.add(p.asString()));
        }
        this.fields = new ArrayList<>();
        if (builder.filterSchema != null) {
            for (String name : builder.filterSchema.path("properties").propertyNames()) {
                if (!name.startsWith("$")) {
                    fields.add(name);
                }
            }
        }
        this.prefix = builder.pointerPrefix;
    }

    /** A validator that checks only the published grammar and the default limits. */
    public static FilterValidator grammarOnly() {
        return builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    /** The first problem with {@code filter}, or empty if it may be evaluated. */
    public Optional<Problem> validate(JsonNode filter) {
        try {
            check(filter);
            return Optional.empty();
        } catch (Problem problem) {
            return Optional.of(problem);
        }
    }

    /** Throws the first {@link Problem} with {@code filter}. */
    public void check(JsonNode filter) {
        // 1. The published grammar.
        List<Error> errors = grammar.validate(filter);
        if (!errors.isEmpty()) {
            Error extra = firstExtraMember(errors);
            if (extra != null) {
                throw new Problem(Condition.MALFORMED_QUERY, extra.getProperty() + " is not an OpenPredicate operator.",
                        at(append(path(extra), extra.getProperty())));
            }
            Error deepest = deepest(errors);
            throw new Problem(Condition.MALFORMED_QUERY,
                    "Not a well-formed OpenPredicate filter: " + deepest.getMessage() + ".", at(path(deepest)));
        }

        // 2. The §7 limits.
        int[] measured = measure(filter, 1);
        if (measured[0] > limits.maxDepth() || measured[1] > limits.maxClauses()) {
            throw new Problem(Condition.QUERY_TOO_COMPLEX, "The filter is " + measured[0] + " deep with " + measured[1]
                    + " clauses; the limits are " + limits.maxDepth() + " and " + limits.maxClauses() + ".", prefix);
        }
        Longest longest = longestSet(filter, List.of());
        if (longest.length > limits.maxSetLength()) {
            throw new Problem(Condition.QUERY_TOO_COMPLEX, "A set of " + longest.length + " members; the limit is "
                    + limits.maxSetLength() + ".", at(longest.path));
        }

        // 3. The resource's generated schema.
        if (resource != null) {
            errors = resource.validate(filter);
            if (!errors.isEmpty()) {
                throw resourceProblem(errors);
            }
        }

        // 4. §5.5 escapes.
        List<Object> bad = badLike(filter, List.of());
        if (bad != null) {
            throw new Problem(Condition.INVALID_OPERAND, bad.get(bad.size() - 1) + ": a \\ may only escape %, _ or \\.", at(bad));
        }
    }

    private Problem resourceProblem(List<Error> errors) {
        Error rejected = firstExtraMember(errors);
        if (rejected != null) {
            String name = rejected.getProperty();
            String where = at(append(path(rejected), name));
            if (name.startsWith("$") && !name.startsWith("$$")) {
                String offered = profiles.isEmpty() ? "" : " This endpoint offers " + String.join(", ", profiles) + ".";
                return new Problem(Condition.UNSUPPORTED_OPERATOR, name + " is not available on this field." + offered, where);
            }
            return new Problem(Condition.UNKNOWN_FIELD, "\"" + name + "\" is not a queryable path.", where,
                    Map.of("queryableFields", List.copyOf(fields)));
        }
        Error deepest = deepest(errors);
        List<Object> path = path(deepest);
        List<JsonNode> accepted = new ArrayList<>();
        Error reason = deepest;
        boolean reasonFound = false;
        for (Error e : errors) {
            if (!path(e).equals(path)) {
                continue;
            }
            if (!reasonFound && !e.getKeyword().equals("anyOf") && !e.getKeyword().equals("oneOf")
                    && !e.getKeyword().equals("if") && !e.getKeyword().equals("then") && !e.getKeyword().equals("else")) {
                reason = e;
                reasonFound = true;
            }
            for (JsonNode value : allowedValues(e)) {
                if (!accepted.contains(value)) {
                    accepted.add(value);
                }
            }
        }
        String where = "/" + String.join("/", path.stream().map(Pointers::escape).toList());
        if (!accepted.isEmpty()) {
            List<String> shown = accepted.stream().map(JsonNode::toString).toList();
            List<Object> values = accepted.stream().map(v -> StrictJson.MAPPER.treeToValue(v, Object.class)).toList();
            return new Problem(Condition.INVALID_OPERAND, where + " must be one of: " + String.join(", ", shown) + ".",
                    at(path), Map.of("accepted", values));
        }
        return new Problem(Condition.INVALID_OPERAND, where + ": " + reason.getMessage() + ".", at(path));
    }

    /** The values a {@code const} or {@code enum} failure would have accepted. */
    private static List<JsonNode> allowedValues(Error error) {
        String keyword = error.getKeyword();
        if (!keyword.equals("const") && !keyword.equals("enum")) {
            return List.of();
        }
        JsonNode node = error.getSchemaNode();
        if (node != null && node.isObject() && node.has(keyword)) {
            node = node.get(keyword);
        }
        if (node == null) {
            return List.of();
        }
        if (keyword.equals("const")) {
            return List.of(node);
        }
        List<JsonNode> out = new ArrayList<>();
        node.forEach(out::add);
        return out;
    }

    private static Error firstExtraMember(List<Error> errors) {
        for (Error e : errors) {
            if (e.getKeyword().equals("additionalProperties") && e.getProperty() != null) {
                return e;
            }
        }
        return null;
    }

    private static Error deepest(List<Error> errors) {
        Error deepest = errors.get(0);
        for (Error e : errors) {
            if (e.getInstanceLocation().getNameCount() > deepest.getInstanceLocation().getNameCount()) {
                deepest = e;
            }
        }
        return deepest;
    }

    private static List<Object> path(Error error) {
        NodePath location = error.getInstanceLocation();
        List<Object> out = new ArrayList<>(location.getNameCount());
        for (int i = 0; i < location.getNameCount(); i++) {
            out.add(location.getElement(i));
        }
        return out;
    }

    private static List<Object> append(List<Object> path, Object token) {
        List<Object> out = new ArrayList<>(path);
        out.add(token);
        return out;
    }

    private String at(List<Object> path) {
        return Pointers.of(prefix, path);
    }

    /** Nesting depth and clause count (§7). A clause is a field constraint or a logical operator. */
    private static int[] measure(JsonNode node, int depth) {
        int deepest = depth;
        int clauses = 0;
        if (node.isObject()) {
            for (var entry : node.properties()) {
                clauses++;
                String key = entry.getKey();
                JsonNode member = entry.getValue();
                List<JsonNode> nested = new ArrayList<>();
                if (LOGICAL.contains(key) && member.isArray()) {
                    member.forEach(nested::add);
                } else if (key.equals("$not")) {
                    nested.add(member);
                }
                for (JsonNode inner : nested) {
                    int[] m = measure(inner, depth + 1);
                    deepest = Math.max(deepest, m[0]);
                    clauses += m[1];
                }
            }
        }
        return new int[] {deepest, clauses};
    }

    private record Longest(int length, List<Object> path) {}

    private static Longest longestSet(JsonNode node, List<Object> path) {
        Longest longest = new Longest(0, List.of());
        if (node.isObject()) {
            for (var entry : node.properties()) {
                List<Object> here = append(path, entry.getKey());
                JsonNode member = entry.getValue();
                if (SETS.contains(entry.getKey()) && member.isArray() && member.size() > longest.length) {
                    longest = new Longest(member.size(), here);
                }
                Longest inner = longestSet(member, here);
                if (inner.length > longest.length) {
                    longest = inner;
                }
            }
        } else if (node.isArray()) {
            for (int n = 0; n < node.size(); n++) {
                Longest inner = longestSet(node.get(n), append(path, n));
                if (inner.length > longest.length) {
                    longest = inner;
                }
            }
        }
        return longest;
    }

    /** §5.5: a backslash escapes the next character, which must be {@code %}, {@code _} or {@code \}. */
    static boolean wellEscaped(String pattern) {
        for (int i = 0; i < pattern.length(); i++) {
            if (pattern.charAt(i) == '\\') {
                if (i + 1 == pattern.length() || "%_\\".indexOf(pattern.charAt(i + 1)) < 0) {
                    return false;
                }
                i++;
            }
        }
        return true;
    }

    private static List<Object> badLike(JsonNode node, List<Object> path) {
        if (node.isObject()) {
            for (var entry : node.properties()) {
                List<Object> here = append(path, entry.getKey());
                JsonNode member = entry.getValue();
                if (LIKE.matcher(entry.getKey()).matches() && member.isString() && !wellEscaped(member.asString())) {
                    return here;
                }
                List<Object> found = badLike(member, here);
                if (found != null) {
                    return found;
                }
            }
        } else if (node.isArray()) {
            for (int n = 0; n < node.size(); n++) {
                List<Object> found = badLike(node.get(n), append(path, n));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** Configures a {@link FilterValidator}. */
    public static final class Builder {
        private JsonNode filterSchema;
        private JsonNode capabilities;
        private Limits limits;
        private String pointerPrefix = "/filter";

        private Builder() {}

        /** The resource's generated filter schema. Without one, only the grammar is checked. */
        public Builder filterSchema(JsonNode filterSchema) {
            this.filterSchema = filterSchema;
            return this;
        }

        /** The matching §2.2 capability document; its {@code limits} and {@code profiles} are used. */
        public Builder capabilities(JsonNode capabilities) {
            this.capabilities = capabilities;
            return this;
        }

        /** Limits that override the capability document's. */
        public Builder limits(Limits limits) {
            this.limits = limits;
            return this;
        }

        /** Where the filter sits in the request body, for the pointers in problems. */
        public Builder pointerPrefix(String pointerPrefix) {
            this.pointerPrefix = pointerPrefix;
            return this;
        }

        public FilterValidator build() {
            return new FilterValidator(this);
        }
    }
}

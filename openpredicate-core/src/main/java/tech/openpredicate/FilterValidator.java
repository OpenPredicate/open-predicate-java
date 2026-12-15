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
 * Validates filters for one resource, in four stages, so that each rejection gets the right
 * SPEC.md §8 condition.
 *
 * <ol>
 *   <li>The published grammar. Whatever fails it is {@code malformed-query}: a misspelled
 *       operator, a wrong shape. The generated schema cannot tell {@code $eqq} from an operator it
 *       does not offer, since both are a {@code $} member it does not allow.
 *   <li>The §7 limits, before any work proportional to the filter. The clauses inside
 *       {@code $some} and {@code $every} count, and each nests a level deeper.
 *   <li>The resource's generated filter schema. A disallowed {@code $} member is
 *       {@code unsupported-operator}, carrying the operators the schema accepts there as
 *       {@code acceptedOperators}; any other disallowed member {@code unknown-field}, carrying the
 *       paths accepted there as {@code queryableFields} (inside a quantifier, the members of its
 *       elements); and anything else {@code invalid-operand}.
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
    private final JsonNode filterSchema;
    private final Limits limits;
    private final List<String> profiles;
    private final List<String> fields;
    private final String prefix;

    private FilterValidator(Builder builder) {
        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
                b -> b.schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));
        this.grammar = registry.getSchema(Grammar.shared());
        this.resource = builder.filterSchema == null ? null : registry.getSchema(builder.filterSchema);
        this.filterSchema = builder.filterSchema;
        JsonNode capabilities = builder.capabilities;
        Limits base = Limits.DEFAULTS.with(capabilities == null ? null : capabilities.get("limits"));
        this.limits = builder.limits != null ? builder.limits : base;
        this.profiles = new ArrayList<>();
        if (capabilities != null) {
            capabilities.path("profiles").forEach(p -> profiles.add(p.asString()));
        }
        this.fields = new ArrayList<>();
        if (builder.filterSchema != null) {
            fields.addAll(members(builder.filterSchema, false));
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
            // The schema object that refused the member: a filter's, whose members are fields and
            // logical operators, or a constraint's, whose members are operators.
            JsonNode refusing = refusing(rejected);
            if (isOperator(name)) {
                boolean filter = refusing != null && !members(refusing, false).isEmpty();
                String offered = profiles.isEmpty() ? "" : " This endpoint offers " + String.join(", ", profiles) + ".";
                String detail = name + (filter ? " is not accepted in a filter here." : " is not available on this field.") + offered;
                return refusing == null
                        ? new Problem(Condition.UNSUPPORTED_OPERATOR, detail, where)
                        : new Problem(Condition.UNSUPPORTED_OPERATOR, detail, where, Map.of("acceptedOperators", members(refusing, true)));
            }
            // §8: inside a quantifier, the members its elements hold, as written there.
            return new Problem(Condition.UNKNOWN_FIELD, "\"" + name + "\" is not a queryable path.", where,
                    Map.of("queryableFields", refusing == null ? List.copyOf(fields) : members(refusing, false)));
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

    private static boolean isOperator(String name) {
        return name.startsWith("$") && !name.startsWith("$$");
    }

    /** The operators ({@code operators}) or the field paths of a schema object's {@code properties}. */
    private static List<String> members(JsonNode schema, boolean operators) {
        List<String> out = new ArrayList<>();
        for (String name : schema.path("properties").propertyNames()) {
            if (isOperator(name) == operators) {
                out.add(name);
            }
        }
        return out;
    }

    /** The schema object whose {@code additionalProperties} refused a member, or null if it cannot be found. */
    private JsonNode refusing(Error error) {
        if (error.getSchemaLocation() == null || error.getSchemaLocation().getFragment() == null) {
            return null;
        }
        NodePath fragment = error.getSchemaLocation().getFragment();
        JsonNode node = filterSchema;
        for (int i = 0; i < fragment.getNameCount() - 1 && node != null; i++) {
            Object token = fragment.getElement(i);
            node = token instanceof Integer index ? node.get(index) : node.get(token.toString());
        }
        return node != null && node.isObject() && node.has("properties") ? node : null;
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

    /**
     * Nesting depth and clause count (§7). A clause is a field constraint or a logical operator.
     * A {@code $some} or {@code $every} nests its condition a level deeper, and the clauses in it
     * count like any other (§7): a filter's, or, over an array of scalars, the constraint itself.
     */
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
                if (!isOperator(key)) {
                    int[] m = quantified(member, depth);
                    deepest = Math.max(deepest, m[0]);
                    clauses += m[1];
                }
            }
        }
        return new int[] {deepest, clauses};
    }

    /** The quantifiers in a constraint, through a field-level {@code $not}: how deep they go, and their clauses. */
    private static int[] quantified(JsonNode constraint, int depth) {
        int deepest = depth;
        int clauses = 0;
        if (constraint.isObject()) {
            for (var entry : constraint.properties()) {
                String op = entry.getKey();
                JsonNode operand = entry.getValue();
                int[] m;
                if ((op.equals("$some") || op.equals("$every")) && operand.isObject()) {
                    if (isFilter(operand)) {
                        m = measure(operand, depth + 1);
                    } else {
                        m = quantified(operand, depth + 1);
                        m = new int[] {Math.max(m[0], depth + 1), m[1] + 1}; // the element's constraint is a clause
                    }
                } else if (op.equals("$not")) {
                    m = quantified(operand, depth);
                } else {
                    continue;
                }
                deepest = Math.max(deepest, m[0]);
                clauses += m[1];
            }
        }
        return new int[] {deepest, clauses};
    }

    /**
     * §5.8: a quantifier's operand is a Filter if the first member that can only belong to one is
     * a field path, {@code $and}, {@code $or} or {@code $nor}, looking through {@code $not}.
     */
    static boolean isFilter(JsonNode node) {
        return Boolean.TRUE.equals(classify(node));
    }

    private static Boolean classify(JsonNode node) {
        for (var entry : node.properties()) {
            String key = entry.getKey();
            if (!isOperator(key) || LOGICAL.contains(key)) {
                return true;
            }
            if (key.equals("$not") && entry.getValue().isObject()) {
                Boolean inner = classify(entry.getValue());
                if (inner != null) {
                    return inner;
                }
                continue;
            }
            return false;
        }
        return null;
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

        /**
         * The matching §2.2 capability document, which is optional; its {@code limits} and
         * {@code profiles} are used. Without one, the §7 defaults apply, and a rejection still says
         * what is accepted, from the filter schema.
         */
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

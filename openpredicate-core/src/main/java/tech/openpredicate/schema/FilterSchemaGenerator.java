package tech.openpredicate.schema;

import static tech.openpredicate.schema.Js.NODES;
import static tech.openpredicate.schema.Js.copy;
import static tech.openpredicate.schema.Js.entries;
import static tech.openpredicate.schema.Js.get;
import static tech.openpredicate.schema.Js.isObject;
import static tech.openpredicate.schema.Js.isString;
import static tech.openpredicate.schema.Js.nullish;
import static tech.openpredicate.schema.Js.truthy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import tech.openpredicate.Grammar;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Derives a per-resource filter schema, and its SPEC.md §2.2 capability document, from a resource's
 * JSON Schema.
 *
 * <p>A port of the specification's {@code tools/generate-filter-schema.mjs}, and held to its
 * output: for the same resource and options the two produce the same schema, the same capability
 * document and the same warnings, and {@link #toJson} serializes them byte for byte as the Node
 * generator writes its files. The published grammar shares one constraint definition across every
 * field; a generated schema gives each queryable path its own, carrying only the operators that
 * apply to it and only the operands it can take, so a value outside a field's domain is a
 * validation failure rather than an empty result set.
 *
 * <p>Errors the Node generator throws are thrown as {@link IllegalArgumentException}, with the
 * same message.
 */
public final class FilterSchemaGenerator {

    /** The generated filter schema, the capability document, and what the generator warned about. */
    public record Result(ObjectNode schema, ObjectNode capabilities, List<String> warnings) {}

    private static final JsonNode GRAMMAR = Grammar.schema();
    private static final List<String> DEFAULT_PROFILES = List.of("core", "strings", "ranges", "collections");
    /**
     * What reaches into an array's elements: the quantifiers, and an equality that compares them
     * whole (SPEC §3.5, §5.1). An array whose elements hold a private member is offered none of these.
     */
    private static final List<String> REACHES_ELEMENTS = List.of("$some", "$every", "$hasAll", "$eq", "$ne", "$in", "$nin");
    /** The logical operators, which no path's {@code operators} can state (SPEC §2.2). */
    private static final List<String> LOGICAL = List.of("$and", "$or", "$nor", "$not");
    /** SPEC §7's RECOMMENDED defaults, published through the capability document (§2.2). */
    private static final Map<String, Integer> DEFAULT_LIMITS = defaultLimits();
    /** Formats whose values are opaque tokens: substring matching on them is noise. */
    private static final Set<String> OPAQUE_FORMATS = Set.of("uuid", "uri", "iri", "email", "ipv4", "ipv6", "duration");
    /** Formats whose lexicographic order coincides with their natural order (SPEC §5.2). */
    private static final Set<String> ORDERED_FORMATS = Set.of("date", "date-time", "time");
    /** Operators whose description earns its place next to every field. */
    private static final Set<String> SURPRISING = Set.of(
            "$and", "$or", "$nor", "$not",
            "$in", "$nin", "$exists", "$isNull", "$type",
            "$like", "$ilike", "$contains", "$regex", "$flags", "$search",
            "$between", "$hasAll", "$size", "$some", "$every", "$unknownAs");
    /** Value-domain keywords worth carrying onto an equality operand. */
    private static final List<String> DOMAIN_KEYWORDS = List.of(
            "enum", "const", "format", "pattern", "minLength", "maxLength",
            "minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum", "multipleOf");
    private static final List<String> FLATTENED = concat(List.of("type", "items", "description", "title"), DOMAIN_KEYWORDS);
    private static final Set<String> SCALARS = Set.of("string", "number", "integer", "boolean");
    private static final List<String> MODES = List.of("all", "brief", "none");

    private static final String SHORTHAND_RULE =
            "A bare scalar is equality: {\"status\": \"open\"} is {\"status\": {\"$eq\": \"open\"}}.";
    private static final List<String> SILENT_RULES = List.of(
            "Sibling members are combined with implicit AND, at every level.",
            SHORTHAND_RULE,
            "Comparisons use three-valued logic: $ne and $not do NOT match records where the field is null or absent. To include those records, add \"$unknownAs\": true to the same constraint.",
            "$in compares the whole field value; it is not array membership. To say something about the elements of an array, quantify: {\"tags\": {\"$some\": {\"$in\": [\"a\"]}}}.");

    private static final Info UNKNOWN = new Info("unknown", false, List.of());

    private FilterSchemaGenerator() {}

    /** {@link #generateFilterSchema(JsonNode, FilterSchemaOptions)} with every option at its default. */
    public static Result generateFilterSchema(JsonNode resource) {
        return generateFilterSchema(resource, FilterSchemaOptions.defaults());
    }

    /**
     * Generates the filter schema for {@code resource}, with its capability document.
     *
     * @throws IllegalArgumentException if the options are refused, a {@code $ref} cannot be
     *     resolved, or the resource has no queryable fields
     */
    public static Result generateFilterSchema(JsonNode resource, FilterSchemaOptions options) {
        Objects.requireNonNull(resource, "resource");
        Objects.requireNonNull(options, "options");
        Generation g = new Generation(resource, options);
        g.emitFilter(g.resource, "__root__", 0, new LinkedHashSet<>(), null, new Generation.Emission());
        if (g.rootFilter == null) {
            throw new IllegalArgumentException("no queryable fields — nothing to generate");
        }
        if (g.include != null) {
            g.pruneToIncluded();
        }

        JsonNode resourceTitle = get(g.resource, "title");
        JsonNode resourceId = get(g.resource, "$id");
        String title = options.title != null ? options.title
                : (nullish(resourceTitle) ? "Resource" : Js.string(resourceTitle)) + " — filter";
        List<String> description = new ArrayList<>();
        description.add("A filter over " + (nullish(resourceTitle) ? "this resource" : Js.string(resourceTitle)) + ", in OpenPredicate.");
        for (String rule : SILENT_RULES) {
            if (g.shorthand || !rule.equals(SHORTHAND_RULE)) {
                description.add(rule);
            }
        }
        String from = !nullish(resourceId) ? Js.string(resourceId) : options.source != null ? options.source : "a resource schema";

        ObjectNode schema = NODES.objectNode();
        schema.put("$schema", "https://json-schema.org/draft/2020-12/schema");
        if (truthyText(options.id)) {
            schema.put("$id", options.id);
        }
        schema.put("title", title);
        schema.put("description", String.join(" ", description));
        schema.put("$comment", "Generated by tools/generate-filter-schema.mjs from " + from
                + " against " + Js.string(get(g.grammar, "$id")) + ". Profiles: " + String.join(", ", g.profiles)
                + (g.excluded.isEmpty() ? "" : " (minus " + String.join(", ", g.excluded) + ")") + ". Do not edit by hand.");
        g.rootFilter.properties().forEach(e -> schema.set(e.getKey(), e.getValue()));
        schema.set("$defs", g.defs);
        return new Result(schema, g.buildCapabilities(options), List.copyOf(g.warnings));
    }

    /** The capability document alone. */
    public static ObjectNode generateCapabilities(JsonNode resource, FilterSchemaOptions options) {
        return generateFilterSchema(resource, options).capabilities();
    }

    /**
     * Serializes as the Node generator writes its files, {@code JSON.stringify(node, null, 2)} and a
     * newline: two-space indentation, {@code "key": value}, members in JavaScript's property order,
     * numbers as JavaScript prints them.
     */
    public static String toJson(JsonNode node) {
        return Js.stringify(node, true) + "\n";
    }

    // -----------------------------------------------------------------------------------------
    // Type inspection
    // -----------------------------------------------------------------------------------------

    record Info(String kind, boolean nullable, List<JsonNode> types) {
        boolean has(String type) {
            return types.stream().anyMatch(t -> isString(t, type));
        }
    }

    static List<JsonNode> typesOf(JsonNode schema) {
        if (!truthy(schema) || !isObject(schema)) {
            return List.of();
        }
        JsonNode type = get(schema, "type");
        if (type != null && type.isString()) {
            return List.of(type);
        }
        if (type != null && type.isArray()) {
            return Js.iterate(type);
        }
        // No explicit "type": infer from whatever else is present.
        Set<String> inferred = new LinkedHashSet<>();
        List<JsonNode> values = new ArrayList<>(concatArgument(get(schema, "const")));
        values.addAll(concatArgument(get(schema, "enum")));
        for (JsonNode value : values) {
            inferred.add(Js.typeName(value));
        }
        if (truthy(get(schema, "properties")) || truthy(get(schema, "additionalProperties"))) {
            inferred.add("object");
        }
        if (truthy(get(schema, "items")) || truthy(get(schema, "prefixItems"))) {
            inferred.add("array");
        }
        return inferred.stream().map(t -> (JsonNode) NODES.stringNode(t)).toList();
    }

    /** One argument of {@code [].concat(x ?? [])}: an array is spread, anything else appended. */
    private static List<JsonNode> concatArgument(JsonNode value) {
        if (nullish(value)) {
            return List.of();
        }
        return value.isArray() ? Js.iterate(value) : List.of(value);
    }

    /** The consts of a closed domain, whether written as {@code enum} or as a union of {@code const}s. */
    static ArrayNode domainValues(JsonNode schema) {
        JsonNode values = get(schema, "enum");
        if (values != null && values.isArray()) {
            return (ArrayNode) values;
        }
        if (get(schema, "const") != null) {
            return Js.array(List.of(get(schema, "const")));
        }
        JsonNode union = union(schema);
        if (union != null && union.isArray() && !union.isEmpty()) {
            List<JsonNode> consts = new ArrayList<>();
            for (JsonNode branch : union) {
                if (!truthy(branch) || get(branch, "const") == null) {
                    return null;
                }
                consts.add(get(branch, "const"));
            }
            return Js.array(consts);
        }
        return null;
    }

    /** {@code schema.oneOf ?? schema.anyOf}. */
    private static JsonNode union(JsonNode schema) {
        JsonNode oneOf = get(schema, "oneOf");
        return nullish(oneOf) ? get(schema, "anyOf") : oneOf;
    }

    static Info classify(JsonNode schema) {
        List<JsonNode> types = typesOf(schema);
        // A closed domain that leaves null out cannot hold null, whatever "type" says.
        ArrayNode consts = domainValues(schema);
        boolean nullable = types.stream().anyMatch(t -> isString(t, "null")) && (consts == null || any(consts, JsonNode::isNull));
        List<JsonNode> nonNull = types.stream().filter(t -> !isString(t, "null")).toList();
        if (nonNull.isEmpty()) {
            return new Info("unknown", nullable, nonNull);
        }
        if (nonNull.size() == 1 && isString(nonNull.get(0), "array")) {
            return new Info("array", nullable, nonNull);
        }
        if (nonNull.size() == 1 && isString(nonNull.get(0), "object")) {
            return new Info("object", nullable, nonNull);
        }
        if (nonNull.stream().allMatch(t -> t.isString() && SCALARS.contains(t.stringValue()))) {
            return new Info("scalar", nullable, nonNull);
        }
        return new Info("mixed", nullable, nonNull);
    }

    // -----------------------------------------------------------------------------------------
    // Field paths (SPEC §3.2, §3.3)
    // -----------------------------------------------------------------------------------------

    static String escapeKey(String key) {
        String escaped = key.replaceAll("([.\\[\\]\\\\])", "\\\\$1");
        return escaped.startsWith("$") ? "$" + escaped : escaped;
    }

    /** A glob as the JS builds it: {@code *} is {@code .*}, which does not cross a line terminator. */
    static Pattern globToRegExp(String glob) {
        return Pattern.compile(java.util.Arrays.stream(glob.split("\\*", -1))
                .map(Pattern::quote)
                .collect(Collectors.joining("[^\\n\\r\\u2028\\u2029]*")));
    }

    /**
     * A {@code $defs} name from a path. The {@code [*]} rewrite is kept from the JS, though no hint
     * can contain it: {@link #escapeKey} escapes brackets.
     */
    static String sanitize(String text) {
        String s = text.replace("[*]", "_elem").replaceAll("[^A-Za-z0-9]+", "_").replaceAll("^_+|_+$", "");
        return s.isEmpty() ? "field" : s;
    }

    /** {@code JSON Pointer} resolution as the JS performs it, URI-decoding each token. */
    static JsonNode jsonPointer(JsonNode root, String pointer) {
        if (pointer.equals("") || pointer.equals("#")) {
            return root;
        }
        String[] parts = (pointer.startsWith("#") ? pointer.substring(1) : pointer).split("/", -1);
        JsonNode node = root;
        for (int i = 1; i < parts.length; i++) {
            String key = Js.decodeUriComponent(parts[i]).replace("~1", "/").replace("~0", "~");
            if (nullish(node)) {
                return null;
            }
            node = Js.member(node, key);
        }
        return node;
    }

    private static boolean truthyText(String s) {
        return s != null && !s.isEmpty();
    }

    // -----------------------------------------------------------------------------------------
    // One run of the generator: the JS `ctx`
    // -----------------------------------------------------------------------------------------

    /** A queryable path, and what emission records about it as it goes. */
    static final class Field {
        String path;
        String nameHint;
        JsonNode schema;
        Info info;
        boolean present;
        JsonNode ext;
        String kind;
        JsonNode items;
        Info itemInfo;
        Set<String> trail;
        int depth;

        String valueDef;
        String orderedDef;
        String itemDef;
        String constraintDef;
        ObjectNode elementTarget;
        boolean elementTried;
        /** Whether the element's fields describe every member it holds, and whether one is private (SPEC §3.5). */
        boolean elementComplete;
        boolean elementPrivate;
        List<String> operators;

        Field(String path, JsonNode schema, Info info, boolean present, JsonNode ext, String kind) {
            this.path = path;
            this.schema = schema;
            this.info = info;
            this.present = present;
            this.ext = ext;
            this.kind = kind;
        }
    }

    private static final class Generation {
        final JsonNode grammar;
        final JsonNode root;
        final Set<String> enabled;
        final ObjectNode defs = NODES.objectNode();
        final Set<String> reserved = new LinkedHashSet<>(List.of("Size"));
        final List<String> warnings = new ArrayList<>();
        final JsonNode resource;

        final List<String> profiles;
        final List<String> complete;
        final List<String> excluded;
        final ObjectNode limits;
        final int maxDepth;
        final Integer maxFilterDepth;
        final boolean shorthand;
        final String descriptions;
        final List<String> include;
        final List<Pattern> exclude;

        ObjectNode rootFilter;
        List<Field> rootFields;
        List<ObjectNode> rootLevels;

        /** {@code prepare(resource, options)}. */
        Generation(JsonNode resource, FilterSchemaOptions options) {
            this.grammar = options.grammar != null ? options.grammar : GRAMMAR;
            this.profiles = options.profiles != null ? options.profiles : DEFAULT_PROFILES;

            if (options.descriptions != null && !MODES.contains(options.descriptions)) {
                throw new IllegalArgumentException("--descriptions must be one of " + String.join(", ", MODES));
            }
            List<String> known = keys(get(grammar, "x-profiles"));
            for (String p : profiles) {
                if (!known.contains(p)) {
                    throw new IllegalArgumentException("unknown profile \"" + p + "\"; the grammar defines " + String.join(", ", known));
                }
            }
            if (options.maxFilterDepth != null && options.maxFilterDepth < 1) {
                throw new IllegalArgumentException("--max-filter-depth must be an integer of 1 or more, got " + options.maxFilterDepth);
            }
            if (options.maxDepth != null && options.maxDepth < 0) {
                throw new IllegalArgumentException("--max-depth must be an integer of 0 or more, got " + options.maxDepth);
            }

            Selection selection = selectOperators(options);
            this.enabled = selection.enabled;
            this.complete = selection.complete;
            this.excluded = selection.excluded;
            this.limits = resolveLimits(options);

            this.root = resource;
            JsonNode entry = truthyText(options.pointer) ? jsonPointer(resource, options.pointer) : resource;
            if (entry == null) {
                throw new IllegalArgumentException("--pointer \"" + options.pointer + "\" does not resolve");
            }
            this.resource = flatten(entry, new LinkedHashSet<>());

            this.maxDepth = options.maxDepth != null ? options.maxDepth : 3;
            this.maxFilterDepth = options.maxFilterDepth;
            this.shorthand = options.shorthand;
            this.descriptions = options.descriptions != null ? options.descriptions : "brief";
            this.include = options.include;
            this.exclude = (options.exclude != null ? options.exclude : List.<String>of()).stream()
                    .map(FilterSchemaGenerator::globToRegExp).toList();
        }

        void warn(String message) {
            warnings.add(message);
        }

        JsonNode constraintObject() {
            return get(get(grammar, "$defs"), "ConstraintObject");
        }

        // -------------------------------------------------------------------------------------
        // Capability selection
        // -------------------------------------------------------------------------------------

        record Selection(Set<String> enabled, List<String> complete, List<String> excluded) {}

        /**
         * The operator set the generated schema will offer: profiles first, then the
         * operator-level refinement, then the operators whose dependency was dropped.
         */
        Selection selectOperators(FilterSchemaOptions options) {
            Map<String, List<String>> byProfile = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> e : entries(get(grammar, "x-profiles"))) {
                byProfile.put(e.getKey(), texts(e.getValue()));
            }
            Set<String> defined = new LinkedHashSet<>();
            byProfile.values().forEach(defined::addAll);

            for (String[] check : new String[][] {{"operators", "--operators"}, {"dropOperators", "--drop-operators"}}) {
                List<String> names = check[0].equals("operators") ? options.operators : options.dropOperators;
                for (String op : names != null ? names : List.<String>of()) {
                    if (!defined.contains(op)) {
                        throw new IllegalArgumentException("unknown operator \"" + op + "\" in " + check[1]
                                + "; the grammar defines " + String.join(", ", defined));
                    }
                }
            }

            Set<String> enabled = new LinkedHashSet<>();
            profiles.forEach(p -> enabled.addAll(byProfile.get(p)));

            if (options.operators != null) {
                for (String op : options.operators) {
                    if (!enabled.contains(op)) {
                        String profile = byProfile.entrySet().stream().filter(e -> e.getValue().contains(op))
                                .map(Map.Entry::getKey).findFirst().orElse("undefined");
                        warn("--operators names \"" + op + "\", which the \"" + profile + "\" profile supplies; "
                                + "add it to --profiles for the operator to take effect.");
                    }
                }
                Set<String> selected = new LinkedHashSet<>();
                options.operators.stream().filter(enabled::contains).forEach(selected::add);
                enabled.clear();
                enabled.addAll(selected);
            }
            if (options.dropOperators != null) {
                options.dropOperators.forEach(enabled::remove);
            }

            // A kept operator whose dependency was dropped would be present in the schema and
            // impossible to use. The rule is read off the grammar (today: $flags needs $regex).
            JsonNode dependentRequired = get(constraintObject(), "dependentRequired");
            for (Map.Entry<String, JsonNode> e : entries(nullish(dependentRequired) ? NODES.objectNode() : dependentRequired)) {
                String trigger = e.getKey();
                if (!enabled.contains(trigger)) {
                    continue;
                }
                List<String> missing = texts(e.getValue()).stream().filter(op -> !enabled.contains(op)).toList();
                if (missing.isEmpty()) {
                    continue;
                }
                enabled.remove(trigger);
                warn("\"" + trigger + "\" requires " + String.join(", ", missing) + " beside it, so it is excluded too.");
            }

            if (enabled.isEmpty()) {
                throw new IllegalArgumentException("the selection leaves no operators enabled");
            }

            // SPEC §2.1: a profile, core included, is listed only when implemented in full.
            Set<String> requested = new LinkedHashSet<>();
            profiles.forEach(p -> requested.addAll(byProfile.get(p)));
            List<String> excluded = requested.stream().filter(op -> !enabled.contains(op)).toList();
            List<String> complete = profiles.stream().filter(p -> enabled.containsAll(byProfile.get(p))).toList();
            for (String p : profiles) {
                if (complete.contains(p)) {
                    continue;
                }
                String missing = byProfile.get(p).stream().filter(op -> !enabled.contains(op)).collect(Collectors.joining(", "));
                warn("profile \"" + p + "\" is not offered in full (" + missing + " excluded), so it is omitted from the capability document's profiles (SPEC §2.1).");
            }
            return new Selection(enabled, complete, excluded);
        }

        /** SPEC §7's limits, merged over the defaults, with {@code maxFilterDepth} published as maxDepth. */
        ObjectNode resolveLimits(FilterSchemaOptions options) {
            Map<String, JsonNode> given = options.limits != null ? options.limits : Map.of();
            for (Map.Entry<String, JsonNode> e : given.entrySet()) {
                String key = e.getKey();
                if (!DEFAULT_LIMITS.containsKey(key)) {
                    throw new IllegalArgumentException("unknown limit \"" + key + "\"; --limits takes "
                            + String.join(", ", DEFAULT_LIMITS.keySet()));
                }
                if (!Js.isInteger(e.getValue()) || e.getValue().doubleValue() < 1) {
                    throw new IllegalArgumentException("limit \"" + key + "\" must be a positive integer, got "
                            + Js.stringify(e.getValue(), false));
                }
            }
            ObjectNode limits = NODES.objectNode();
            DEFAULT_LIMITS.forEach(limits::put);
            given.forEach((k, v) -> limits.set(k, copy(v)));
            if (options.maxFilterDepth != null) {
                JsonNode maxDepth = given.get("maxDepth");
                if (maxDepth == null) {
                    limits.put("maxDepth", options.maxFilterDepth);
                } else if (maxDepth.doubleValue() != options.maxFilterDepth) {
                    warn("--limits maxDepth is " + Js.string(maxDepth) + " but the schema refuses logical nesting past "
                            + options.maxFilterDepth + "; the published limit is the looser claim.");
                }
            }
            return limits;
        }

        // -------------------------------------------------------------------------------------
        // $ref resolution and allOf flattening
        // -------------------------------------------------------------------------------------

        /**
         * Follows local $refs to a concrete node. {@code trail} accumulates the pointers crossed on
         * this branch so a recursive schema terminates: a ref already on it resolves to null.
         */
        JsonNode deref(JsonNode node, Set<String> trail) {
            JsonNode cur = node;
            for (int hops = 0; truthy(cur) && cur.isObject() && get(cur, "$ref") != null && get(cur, "$ref").isString(); hops++) {
                String ref = cur.get("$ref").stringValue();
                if (!ref.startsWith("#")) {
                    throw new IllegalArgumentException("only local $ref is supported; found \"" + ref + "\". Bundle the schema first.");
                }
                if (hops > 32) {
                    throw new IllegalArgumentException("$ref chain too long at \"" + ref + "\"");
                }
                if (trail.contains(ref)) {
                    return null;
                }
                trail.add(ref);
                JsonNode target = jsonPointer(root, ref);
                if (target == null) {
                    throw new IllegalArgumentException("unresolvable $ref: \"" + ref + "\"");
                }
                cur = target;
            }
            return cur;
        }

        /** Shallow-merges allOf branches so a composed resource schema still yields fields. */
        JsonNode flatten(JsonNode node, Set<String> trail) {
            JsonNode resolved = deref(node, trail);
            if (!truthy(resolved) || !isObject(resolved)) {
                return resolved;
            }
            JsonNode allOf = get(resolved, "allOf");
            if (allOf == null || !allOf.isArray()) {
                return resolved;
            }
            ObjectNode merged = NODES.objectNode();
            for (Map.Entry<String, JsonNode> e : entries(resolved)) {
                if (!e.getKey().equals("allOf")) {
                    merged.set(e.getKey(), e.getValue());
                }
            }
            for (JsonNode branch : allOf) {
                JsonNode b = flatten(branch, new LinkedHashSet<>(trail));
                if (!truthy(b) || !isObject(b)) {
                    continue;
                }
                ObjectNode properties = NODES.objectNode();
                JsonNode own = get(merged, "properties");
                for (Map.Entry<String, JsonNode> e : entries(get(b, "properties"))) {
                    properties.set(e.getKey(), e.getValue());
                }
                for (Map.Entry<String, JsonNode> e : entries(own)) {
                    properties.set(e.getKey(), e.getValue());
                }
                merged.set("properties", properties);
                JsonNode required = get(b, "required");
                if (required != null && required.isArray()) {
                    List<JsonNode> union = new ArrayList<>();
                    for (JsonNode r : Js.iterate(required)) {
                        addUnique(union, r);
                    }
                    JsonNode mine = get(merged, "required");
                    for (JsonNode r : mine != null && mine.isArray() ? Js.iterate(mine) : List.<JsonNode>of()) {
                        addUnique(union, r);
                    }
                    merged.set("required", Js.array(union));
                }
                for (String k : FLATTENED) {
                    if (get(merged, k) == null && get(b, k) != null) {
                        merged.set(k, get(b, k));
                    }
                }
            }
            return merged;
        }

        // -------------------------------------------------------------------------------------
        // Field collection
        // -------------------------------------------------------------------------------------

        /**
         * Walks one object schema and returns the queryable paths beneath it. Nested objects
         * contribute dotted paths; arrays stop the descent and are addressed through $some/$every.
         */
        List<Field> collectFields(JsonNode node, int depth, Set<String> trail, boolean[] hidden) {
            List<Field> out = new ArrayList<>();
            walk(out, node, "", true, depth, new LinkedHashSet<>(trail), hidden);
            return out;
        }

        /**
         * {@code hidden[0]} is set when a member is left undescribed, which rules out equality over the
         * whole; {@code hidden[1]} when it is private (marked or excluded), which rules out everything
         * that reaches an array's elements (SPEC §3.5).
         */
        private void walk(List<Field> out, JsonNode schemaNode, String prefix, boolean alwaysPresent, int depth, Set<String> trail,
                boolean[] hidden) {
            JsonNode schema = flatten(schemaNode, trail);
            if (!truthy(schema) || !isObject(schema) || !truthy(get(schema, "properties"))) {
                return;
            }
            JsonNode requiredNode = get(schema, "required");
            Set<String> required = new LinkedHashSet<>();
            // Draft 3 wrote "required": true on the property; only an array names members.
            for (JsonNode r : requiredNode != null && requiredNode.isArray() ? Js.iterate(requiredNode) : List.<JsonNode>of()) {
                if (r.isString()) {
                    required.add(r.stringValue());
                }
            }

            for (Map.Entry<String, JsonNode> e : entries(get(schema, "properties"))) {
                String name = e.getKey();
                JsonNode rawProp = e.getValue();
                Set<String> branchTrail = new LinkedHashSet<>(trail);
                JsonNode prop = flatten(rawProp, branchTrail);
                if (!truthy(prop) || !isObject(prop)) {
                    continue;
                }

                JsonNode ext = get(rawProp, "x-open-predicate");
                if (nullish(ext)) {
                    ext = get(prop, "x-open-predicate");
                }
                if (isFalse(ext) || isFalse(get(ext, "queryable"))) {
                    hidden[0] = true;
                    hidden[1] = true;
                    continue;
                }

                String path = prefix + escapeKey(name);
                if (exclude.stream().anyMatch(rx -> rx.matcher(path).matches())) {
                    hidden[0] = true;
                    hidden[1] = true;
                    continue;
                }

                boolean present = alwaysPresent && required.contains(name);
                Info info = classify(prop);

                if (info.kind.equals("unknown")) {
                    warn("skipped \"" + path + "\": no discoverable type. Add \"type\", or \"x-open-predicate\": {\"operators\": [...]}.");
                    hidden[0] = true;
                    continue;
                }

                if (info.kind.equals("object")) {
                    // The object itself is queryable only for presence; its members carry the predicates.
                    if (!present) {
                        out.add(new Field(path, prop, info, present, ext, "object"));
                    }
                    if (depth + 1 <= maxDepth) {
                        walk(out, prop, path + ".", present, depth + 1, branchTrail, hidden);
                    } else {
                        warn("stopped at \"" + path + "\": --max-depth " + maxDepth + " reached.");
                        hidden[0] = true;
                    }
                    continue;
                }

                if (info.kind.equals("array")) {
                    JsonNode itemsNode = get(prop, "items");
                    JsonNode items = flatten(nullish(itemsNode) ? NODES.objectNode() : itemsNode, branchTrail);
                    Field field = new Field(path, prop, info, present, ext, "array");
                    field.items = items;
                    field.itemInfo = truthy(items) ? classify(items) : UNKNOWN;
                    field.trail = branchTrail;
                    field.depth = depth;
                    out.add(field);
                    continue;
                }

                out.add(new Field(path, prop, info, present, ext, info.kind));
            }
        }

        // -------------------------------------------------------------------------------------
        // Operator selection
        // -------------------------------------------------------------------------------------

        List<String> operatorsFor(Field field) {
            JsonNode override = get(field.ext, "operators");
            if (override != null && override.isArray()) {
                // Only an operator of the constraint object can stand on a field: $and is a Filter's,
                // and $field and $literal are operands, which would get an operand schema that
                // accepts anything.
                JsonNode fieldLevel = constraintObject().get("properties");
                List<String> ops = new ArrayList<>();
                for (JsonNode op : override) {
                    if (!op.isString() || !enabled.contains(op.stringValue())) {
                        continue;
                    }
                    if (fieldLevel != null && fieldLevel.has(op.stringValue())) {
                        ops.add(op.stringValue());
                    } else {
                        warn("\"" + field.path + "\": x-open-predicate names \"" + op.stringValue()
                                + "\", which is not an operator a field takes; omitted.");
                    }
                }
                return ops;
            }

            List<String> ops = new ArrayList<>();
            Info info = field.info;
            JsonNode format = get(field.schema, "format");
            boolean closed = domainValues(field.schema) != null;

            if (field.kind.equals("object")) {
                push(ops, "$exists");
                if (info.nullable) {
                    push(ops, "$isNull");
                }
                pushUnknownAs(ops, field, info);
                return ops;
            }

            if (field.kind.equals("array")) {
                // An element type that could not be resolved leaves nothing to type an operand
                // against: length and presence are all that can be offered honestly.
                if (field.itemInfo == null || field.itemInfo.kind.equals("unknown")) {
                    warn("\"" + field.path + "\": element type unresolved; only $size and presence are queryable.");
                    push(ops, "$size");
                    if (!field.present) {
                        push(ops, "$exists");
                    }
                    if (info.nullable) {
                        push(ops, "$isNull");
                    }
                    push(ops, "$not");
                    pushUnknownAs(ops, field, info);
                    return ops;
                }
                push(ops, "$eq", "$ne");
                if (field.itemInfo.kind.equals("object") || field.itemInfo.kind.equals("scalar")) {
                    push(ops, "$some", "$every");
                }
                if (field.itemInfo.kind.equals("scalar")) {
                    push(ops, "$hasAll");
                }
                push(ops, "$size");
                if (!field.present) {
                    push(ops, "$exists");
                }
                if (info.nullable) {
                    push(ops, "$isNull");
                }
                push(ops, "$not");
                pushUnknownAs(ops, field, info);
                return ops;
            }

            boolean isString = info.has("string");
            boolean isNumeric = info.has("number") || info.has("integer");
            boolean isBoolean = info.types.size() == 1 && isString(info.types.get(0), "boolean");
            boolean orderedFormat = format != null && format.isString() && ORDERED_FORMATS.contains(format.stringValue());
            boolean opaqueFormat = format != null && format.isString() && OPAQUE_FORMATS.contains(format.stringValue());

            push(ops, "$eq", "$ne");
            // $in over a two-valued domain says nothing $eq does not.
            if (!isBoolean) {
                push(ops, "$in", "$nin");
            }
            if (isNumeric || (isString && orderedFormat)) {
                push(ops, "$gt", "$gte", "$lt", "$lte");
                push(ops, "$between", "$nbetween");
            }
            // Pattern matching is meaningful on free text only.
            if (isString && !closed && !opaqueFormat && !orderedFormat) {
                push(ops, "$like", "$nlike", "$ilike", "$nilike", "$startsWith", "$endsWith", "$contains");
                push(ops, "$regex", "$flags");
                push(ops, "$search");
            }
            // $type only earns its place where the type is genuinely a union.
            if (info.types.size() > 1) {
                push(ops, "$type");
            }
            if (!field.present) {
                push(ops, "$exists");
            }
            if (info.nullable) {
                push(ops, "$isNull");
            }
            push(ops, "$not");
            pushUnknownAs(ops, field, info);
            return ops;
        }

        private void push(List<String> ops, String... names) {
            for (String n : names) {
                if (enabled.contains(n)) {
                    ops.add(n);
                }
            }
        }

        /** $unknownAs only earns its place where UNKNOWN is reachable. */
        private void pushUnknownAs(List<String> ops, Field field, Info info) {
            if (!field.present || info.nullable) {
                push(ops, "$unknownAs");
            }
        }

        // -------------------------------------------------------------------------------------
        // Operand schemas
        // -------------------------------------------------------------------------------------

        /** The operand schema for the equality family: the field's own value domain. */
        static ObjectNode strictValue(JsonNode schema, Info info) {
            ObjectNode value = NODES.objectNode();
            List<JsonNode> types = new ArrayList<>(info == null ? List.of() : info.types);
            if (info != null && info.nullable) {
                types.add(NODES.stringNode("null"));
            }
            ArrayNode consts = domainValues(schema);
            JsonNode union = union(schema);

            if (consts != null && union != null && union.isArray()
                    && all(union, b -> get(b, "const") != null)
                    && any(union, b -> truthy(get(b, "description")))) {
                // Per-value prose only survives as a union of consts; an enum has nowhere to put it.
                if (!types.isEmpty()) {
                    value.set("type", typeNode(types));
                }
                ArrayNode anyOf = value.putArray("anyOf");
                for (JsonNode b : union) {
                    ObjectNode option = anyOf.addObject();
                    option.set("const", copy(get(b, "const")));
                    if (truthy(get(b, "description"))) {
                        option.set("description", copy(get(b, "description")));
                    }
                }
                return value;
            }

            if (!types.isEmpty()) {
                value.set("type", typeNode(types));
            }
            for (String k : DOMAIN_KEYWORDS) {
                if (get(schema, k) != null) {
                    value.set(k, copy(get(schema, k)));
                }
            }
            // A nullable closed domain already lists null (classify), so it is carried as written.
            return value;
        }

        /** The operand schema for the ordering family: the type, and an ordered format, but no bounds. */
        static ObjectNode looseValue(JsonNode schema, Info info) {
            ObjectNode value = NODES.objectNode();
            value.set("type", typeNode(info.types));
            JsonNode format = get(schema, "format");
            if (truthy(format) && format.isString() && ORDERED_FORMATS.contains(format.stringValue())) {
                value.set("format", format);
            }
            return value;
        }

        static ObjectNode setOf(ObjectNode items) {
            ObjectNode set = NODES.objectNode();
            set.put("type", "array");
            set.put("minItems", 1);
            set.put("uniqueItems", true);
            set.set("items", items);
            return set;
        }

        // -------------------------------------------------------------------------------------
        // Emission
        // -------------------------------------------------------------------------------------

        String defName(String prefix, String hint) {
            String base = prefix + sanitize(hint);
            String name = base;
            for (int n = 2; defs.has(name) || reserved.contains(name); n++) {
                name = base + n;
            }
            reserved.add(name);
            return name;
        }

        /**
         * Copies the operator's own title and description out of the published grammar, so the prose
         * an agent reads lives in exactly one place.
         */
        ObjectNode annotate(String op, ObjectNode schema, boolean fromFilter) {
            JsonNode defsNode = get(grammar, "$defs");
            JsonNode constraintProps = get(constraintObject(), "properties");
            JsonNode filterProps = get(get(defsNode, "Filter"), "properties");
            JsonNode source = get(fromFilter ? filterProps : constraintProps, op);
            if (nullish(source)) {
                source = get(constraintProps, op);
            }
            if (nullish(source)) {
                source = get(filterProps, op);
            }
            JsonNode title = get(source, "title");
            JsonNode description = get(source, "description");
            boolean keep = descriptions.equals("all") || (descriptions.equals("brief") && SURPRISING.contains(op));
            ObjectNode out = NODES.objectNode();
            if (truthy(title)) {
                out.set("title", copy(title));
            }
            if (keep && truthy(description)) {
                out.set("description", copy(description));
            }
            for (Map.Entry<String, JsonNode> e : entries(schema)) {
                out.set(e.getKey(), e.getValue());
            }
            return out;
        }

        ObjectNode emitSizeDef() {
            if (!truthy(defs.get("Size"))) {
                reserved.add("Size");
                JsonNode size = get(get(grammar, "$defs"), "SizeConstraint");
                if (size != null) {
                    defs.set("Size", copy(size));
                }
            }
            return ref("#/$defs/Size");
        }

        /**
         * Carries the published constraint object's dependency keywords over to a generated one, for
         * the triggers whose operator survived, without the $comment that justifies them.
         */
        ObjectNode dependencyRules(ObjectNode props) {
            ObjectNode rules = NODES.objectNode();
            for (String keyword : List.of("dependentSchemas", "dependentRequired")) {
                ObjectNode kept = NODES.objectNode();
                JsonNode source = get(constraintObject(), keyword);
                for (Map.Entry<String, JsonNode> e : entries(nullish(source) ? NODES.objectNode() : source)) {
                    String trigger = e.getKey();
                    if (props.has(trigger)) {
                        JsonNode rule = e.getValue();
                        if (rule.isArray()) {
                            kept.set(trigger, copy(rule));
                        } else {
                            ObjectNode rest = NODES.objectNode();
                            for (Map.Entry<String, JsonNode> r : entries(rule)) {
                                if (!r.getKey().equals("$comment")) {
                                    rest.set(r.getKey(), copy(r.getValue()));
                                }
                            }
                            kept.set(trigger, rest);
                        }
                    }
                }
                if (!kept.isEmpty()) {
                    rules.set(keyword, kept);
                }
            }
            return rules;
        }

        /** Builds the constraint-object subschema for one field, and registers it. */
        ObjectNode emitConstraint(Field field, String prefix) {
            List<String> ops = operatorsFor(field);
            if (ops.isEmpty()) {
                return null;
            }
            // A bounded $not points at a copy of this constraint object with $not removed, so it
            // needs at least one other operator to negate.
            if (maxFilterDepth != null && ops.size() == 1 && ops.get(0).equals("$not")) {
                return null;
            }

            String hint = field.nameHint != null ? field.nameHint : field.path;
            String name = defName(prefix + "C_", hint);
            ObjectNode props = NODES.objectNode();
            String[] negName = {null};
            Set<String> defsBefore = new LinkedHashSet<>(defs.propertyNames());

            for (String op : ops) {
                switch (op) {
                    case "$eq", "$ne" -> {
                        ObjectNode operand;
                        if (field.kind.equals("array")) {
                            operand = NODES.objectNode();
                            operand.put("type", "array");
                            operand.set("items", itemRef(field, prefix, hint));
                        } else {
                            operand = valueRef(field, prefix, hint);
                        }
                        props.set(op, annotate(op, operand, false));
                    }
                    case "$in", "$nin" -> props.set(op, annotate(op, setOf(valueRef(field, prefix, hint)), false));
                    case "$gt", "$gte", "$lt", "$lte" -> props.set(op, annotate(op, orderedRef(field, prefix, hint), false));
                    case "$between", "$nbetween" -> {
                        ObjectNode bounds = NODES.objectNode();
                        bounds.put("type", "array");
                        bounds.put("minItems", 2);
                        bounds.put("maxItems", 2);
                        bounds.set("items", orderedRef(field, prefix, hint));
                        props.set(op, annotate(op, bounds, false));
                    }
                    case "$hasAll" -> {
                        // Element membership needs elements that are scalars.
                        if (field.kind.equals("array") && field.itemInfo != null && field.itemInfo.kind.equals("scalar")) {
                            props.set(op, annotate(op, setOf(itemRef(field, prefix, hint)), false));
                        }
                    }
                    case "$size" -> props.set(op, annotate(op, emitSizeDef(), false));
                    case "$some", "$every" -> {
                        // Both quantifiers take the same element condition: emitted once, referenced
                        // twice, and a failure is not tried (and warned about) a second time.
                        if (!field.elementTried) {
                            field.elementTried = true;
                            field.elementTarget = field.kind.equals("array") ? emitQuantifierTarget(field, prefix) : null;
                        }
                        if (field.elementTarget != null) {
                            props.set(op, annotate(op, field.elementTarget, false));
                        }
                    }
                    case "$not" -> {
                        // Unbounded, $not negates this very constraint object. Where a depth is set,
                        // one negation is allowed: under Kleene logic a negated negation says nothing new.
                        String target;
                        if (maxFilterDepth == null) {
                            target = "#/$defs/" + name;
                        } else {
                            if (negName[0] == null) {
                                negName[0] = defName(prefix + "N_", hint);
                            }
                            target = "#/$defs/" + negName[0];
                        }
                        props.set(op, annotate(op, ref(target), false));
                    }
                    case "$flags" -> {
                        ObjectNode flags = NODES.objectNode();
                        flags.put("type", "string");
                        flags.put("pattern", "^[ims]{0,3}$");
                        props.set(op, annotate(op, flags, false));
                    }
                    default -> {
                        // Everything left takes the operand shape the grammar already gives it.
                        JsonNode base = get(get(constraintObject(), "properties"), op);
                        ObjectNode shape = NODES.objectNode();
                        for (Map.Entry<String, JsonNode> e : entries(nullish(base) ? NODES.objectNode() : base)) {
                            if (!Set.of("title", "description", "$ref").contains(e.getKey())) {
                                shape.set(e.getKey(), copy(e.getValue()));
                            }
                        }
                        props.set(op, annotate(op, shape, false));
                    }
                }
            }

            // An equality whose operand is an object or an array of objects compares every member, so
            // it is offered only where every member is described: through the quantifiers, for an
            // array's elements. None is offered on an object field.
            boolean structural = field.kind.equals("object")
                    || (field.kind.equals("array") && field.itemInfo != null && field.itemInfo.kind.equals("object"));
            if (structural && !(field.kind.equals("array") && field.elementComplete)) {
                for (String op : List.of("$eq", "$ne", "$in", "$nin")) {
                    props.remove(op);
                }
                for (String def : java.util.Arrays.asList(field.valueDef, field.itemDef)) {
                    if (def != null) {
                        defs.remove(def);
                    }
                }
            }
            // Exposing an array exposes its elements' members (SPEC §3.5). Where one of them is
            // private, the array keeps only what reveals none of them: $size, $exists, $isNull.
            if (field.elementPrivate) {
                for (String op : REACHES_ELEMENTS) {
                    props.remove(op);
                }
                warn("\"" + field.path + "\": its elements hold a private member, so only $size, $exists and $isNull are offered (SPEC §3.5).");
            }
            // A dependency that did not survive takes its dependent with it ($flags without $regex).
            JsonNode dependent = get(constraintObject(), "dependentRequired");
            for (Map.Entry<String, JsonNode> e : entries(nullish(dependent) ? NODES.objectNode() : dependent)) {
                if (props.has(e.getKey()) && !all(e.getValue(), r -> r.isString() && props.has(r.stringValue()))) {
                    props.remove(e.getKey());
                }
            }
            // What the capability document lists is what this constraint object accepts (§2.2).
            List<String> offered = new ArrayList<>(props.propertyNames());
            JsonNode override = get(field.ext, "operators");
            if (override != null && override.isArray()) {
                for (String op : ops) {
                    if (!offered.contains(op)) {
                        warn("\"" + field.path + "\": x-open-predicate names \"" + op + "\", which this field cannot take; omitted.");
                    }
                }
            }
            if (offered.isEmpty() || (offered.size() == 1 && offered.get(0).equals("$not"))) {
                // Nothing left to constrain the field with: leave it out, and take back its definitions.
                for (String def : new ArrayList<>(defs.propertyNames())) {
                    if (!defsBefore.contains(def)) {
                        defs.remove(def);
                    }
                }
                warn("\"" + field.path + "\": no operator could be emitted; the field is not queryable.");
                return null;
            }

            if (negName[0] != null) {
                // The same constraint object minus $not, so one negation is expressible and two are not.
                ObjectNode rest = props.deepCopy();
                rest.remove("$not");
                ObjectNode negated = NODES.objectNode();
                negated.put("title", field.path + ", negated");
                negated.put("type", "object");
                negated.put("minProperties", 1);
                negated.setAll(dependencyRules(rest));
                negated.set("properties", rest);
                negated.put("additionalProperties", false);
                defs.set(negName[0], negated);
            }

            ObjectNode constraint = NODES.objectNode();
            constraint.put("title", field.path);
            JsonNode description = get(field.schema, "description");
            if (truthy(description)) {
                constraint.set("description", copy(description));
            }
            constraint.put("type", "object");
            constraint.put("minProperties", 1);
            constraint.setAll(dependencyRules(props));
            constraint.set("properties", props);
            constraint.put("additionalProperties", false);

            defs.set(name, constraint);
            field.constraintDef = name;
            field.operators = List.copyOf(offered);

            // Scalars keep the shorthand: {"status": "open"} is {"status": {"$eq": "open"}}.
            // The two forms are told apart by type, as the grammar's Constraint does
            // (SPEC §4.7): an object is a constraint object, anything else the value. The
            // shorthand is $eq written without its operator, so a field that doesn't offer $eq
            // doesn't offer it either (SPEC §2.1).
            if (field.kind.equals("scalar") && shorthand && offered.contains("$eq")) {
                ObjectNode either = NODES.objectNode();
                either.putObject("if").put("type", "object");
                either.set("then", ref("#/$defs/" + name));
                either.set("else", valueRef(field, prefix, hint));
                return either;
            }
            return ref("#/$defs/" + name);
        }

        private ObjectNode valueRef(Field field, String prefix, String hint) {
            if (field.valueDef == null) {
                field.valueDef = defName(prefix + "V_", hint);
                defs.set(field.valueDef, strictValue(field.schema, field.info));
            }
            return ref("#/$defs/" + field.valueDef);
        }

        private ObjectNode orderedRef(Field field, String prefix, String hint) {
            if (field.orderedDef == null) {
                field.orderedDef = defName(prefix + "O_", hint);
                defs.set(field.orderedDef, looseValue(field.schema, field.info));
            }
            return ref("#/$defs/" + field.orderedDef);
        }

        private ObjectNode itemRef(Field field, String prefix, String hint) {
            if (field.itemDef == null) {
                field.itemDef = defName(prefix + "I_", hint);
                defs.set(field.itemDef, strictValue(nullish(field.items) ? NODES.objectNode() : field.items, field.itemInfo));
            }
            return ref("#/$defs/" + field.itemDef);
        }

        ObjectNode emitQuantifierTarget(Field field, String prefix) {
            if (field.itemInfo != null && field.itemInfo.kind.equals("object")) {
                if (field.depth + 1 > maxDepth) {
                    warn("\"" + field.path + "\": --max-depth reached, $some and $every omitted.");
                    return null;
                }
                String name = defName(prefix + "F_", field.path + "_elem");
                Emission emission = new Emission();
                Set<String> defsBefore = new LinkedHashSet<>(defs.propertyNames());
                ObjectNode filter = emitFilter(field.items, name, field.depth + 1,
                        field.trail != null ? field.trail : new LinkedHashSet<>(), "#/$defs/" + name, emission);
                field.elementPrivate = emission.privateMember;
                if (field.elementPrivate) {
                    // Nothing may reach into these elements, so their filter is not offered at all.
                    for (String def : new ArrayList<>(defs.propertyNames())) {
                        if (!defsBefore.contains(def)) {
                            defs.remove(def);
                        }
                    }
                    return null;
                }
                if (filter == null) {
                    return null;
                }
                field.elementComplete = emission.complete;
                return ref("#/$defs/" + name);
            }
            if (field.itemInfo != null && field.itemInfo.kind.equals("scalar")) {
                // An array of scalars has no member paths, so the element condition is a constraint
                // object over the element value itself (SPEC §5.8).
                Field element = new Field(field.path + " element", nullish(field.items) ? NODES.objectNode() : field.items,
                        field.itemInfo, true, null, "scalar");
                element.nameHint = field.path + "_elem";
                ObjectNode ref = emitConstraint(element, prefix);
                // The quantifiers take the object form only; the scalar shorthand is not part of
                // their operand grammar.
                return element.constraintDef != null ? ref("#/$defs/" + element.constraintDef) : ref;
            }
            return null;
        }

        /**
         * Emits a Filter over one object schema: logical operators plus one property per queryable
         * path, under {@code additionalProperties: false}.
         */
        /** Whether every member of one filter level's object is described, and whether one is private. */
        static final class Emission {
            boolean complete;
            boolean privateMember;
        }

        ObjectNode emitFilter(JsonNode node, String name, int depth, Set<String> trail, String selfRef, Emission emission) {
            boolean isRoot = name.equals("__root__");
            if (!isRoot) {
                reserved.add(name);
            }
            boolean[] hidden = {false, false};
            List<Field> fields = collectFields(node, depth, trail, hidden);
            emission.privateMember = hidden[1];
            if (fields.isEmpty()) {
                warn("no queryable fields found" + (isRoot ? "" : " for " + name) + ".");
                return null;
            }

            String prefix = isRoot ? "" : sanitize(name) + "_";
            ObjectNode fieldProps = NODES.objectNode();
            List<Field> emitted = new ArrayList<>();
            // Every member is exposed when the walk left none out, every field was emitted, and every
            // array of objects among them exposes its own elements' members.
            boolean complete = !hidden[0];
            for (Field field : fields) {
                ObjectNode ref = emitConstraint(field, prefix);
                if (ref == null) {
                    complete = false;
                    continue;
                }
                fieldProps.set(field.path, ref);
                emitted.add(field);
                if (field.kind.equals("array") && (field.itemInfo == null || !field.itemInfo.kind.equals("scalar")) && !field.elementComplete) {
                    complete = false;
                }
                if (field.elementPrivate) {
                    emission.privateMember = true;
                }
            }
            emission.complete = complete;
            if (emitted.isEmpty()) {
                // Logical operators over no field predicates have no base case.
                warn("no constraints could be emitted" + (isRoot ? "" : " for " + name) + ".");
                return null;
            }

            // A bounded depth is a chain of levels, since JSON Schema cannot count how deep an
            // instance already is; every level shares the field properties.
            int levels = maxFilterDepth != null ? maxFilterDepth : 1;
            String hint = isRoot ? "Filter" : name;
            List<String> deeper = new ArrayList<>();
            for (int i = 2; i <= levels; i++) {
                deeper.add(defName("", hint + "_depth_" + i));
            }
            for (int i = 2; i <= levels; i++) {
                defs.set(deeper.get(i - 2), level(i, levels, deeper, selfRef, fieldProps));
            }
            ObjectNode filter = level(1, levels, deeper, selfRef, fieldProps);

            if (isRoot) {
                rootFilter = filter;
                rootFields = emitted;
                // The deeper levels repeat the root's field properties, so include has to reach them.
                rootLevels = deeper.stream().map(l -> (ObjectNode) defs.get(l)).toList();
            } else {
                defs.set(name, filter);
            }
            return filter;
        }

        private ObjectNode level(int i, int levels, List<String> deeper, String selfRef, ObjectNode fieldProps) {
            ObjectNode properties = NODES.objectNode();
            String next = maxFilterDepth == null ? (selfRef != null ? selfRef : "#")
                    : i < levels ? "#/$defs/" + deeper.get(i - 1)
                    : null;
            if (next != null) {
                for (String op : List.of("$and", "$or", "$nor")) {
                    if (!enabled.contains(op)) {
                        continue;
                    }
                    ObjectNode list = NODES.objectNode();
                    list.put("type", "array");
                    list.put("minItems", 1);
                    list.set("items", ref(next));
                    properties.set(op, annotate(op, list, true));
                }
                if (enabled.contains("$not")) {
                    properties.set("$not", annotate("$not", ref(next), true));
                }
            }
            properties.setAll(fieldProps);
            ObjectNode filter = NODES.objectNode();
            filter.put("type", "object");
            filter.put("minProperties", 1);
            filter.set("properties", properties);
            filter.put("additionalProperties", false);
            return filter;
        }

        /** Include is applied after the walk, so a nested path can be named without its parent. */
        void pruneToIncluded() {
            Set<String> keep = new LinkedHashSet<>(include);
            List<ObjectNode> filters = new ArrayList<>();
            filters.add(rootFilter);
            filters.addAll(rootLevels);
            for (ObjectNode filter : filters) {
                ObjectNode properties = (ObjectNode) filter.get("properties");
                for (String path : new ArrayList<>(properties.propertyNames())) {
                    if (!path.startsWith("$") && !keep.contains(path)) {
                        properties.remove(path);
                    }
                }
            }
            JsonNode rootProperties = rootFilter.get("properties");
            for (String path : include) {
                if (!rootProperties.has(path)) {
                    warn("--include names \"" + path + "\", which was not found.");
                }
            }
            rootFields = rootFields.stream().filter(f -> keep.contains(f.path)).toList();
        }

        ObjectNode buildCapabilities(FilterSchemaOptions options) {
            ObjectNode fields = NODES.objectNode();
            addCapabilities(fields, rootFields);
            ObjectNode capabilities = NODES.objectNode();
            JsonNode language = get(grammar, "$id");
            if (language != null) {
                capabilities.set("queryLanguage", copy(language));
            }
            if (truthyText(options.id)) {
                capabilities.put("filterSchema", options.id);
            }
            capabilities.set("profiles", Js.strings(complete));
            // SPEC §2.2: absent means all four, so it is written only when one is declined.
            if (!enabled.containsAll(LOGICAL)) {
                capabilities.set("logicalOperators", Js.strings(LOGICAL.stream().filter(enabled::contains).toList()));
            }
            capabilities.set("fields", fields);
            capabilities.set("limits", limits);
            return capabilities;
        }

        /**
         * One entry per record path. An array's element members are exposed with it (SPEC §3.5), and
         * the filter schema already describes them inside $some and $every.
         */
        private void addCapabilities(ObjectNode fields, List<Field> list) {
            for (Field field : list) {
                String name = field.path;
                ObjectNode entry = NODES.objectNode();
                entry.set("operators", Js.strings(field.operators));
                List<JsonNode> types = field.info.types;
                if (!types.isEmpty()) {
                    entry.set("type", typeNode(types));
                }
                JsonNode format = get(field.schema, "format");
                if (truthy(format)) {
                    entry.set("format", copy(format));
                }
                ArrayNode values = domainValues(field.schema);
                if (values != null) {
                    entry.set("values", copy(values));
                }
                if (field.kind.equals("array") && truthy(field.items)) {
                    ArrayNode itemValues = domainValues(field.items);
                    if (itemValues != null) {
                        entry.set("itemValues", copy(itemValues));
                    }
                }
                JsonNode description = get(field.schema, "description");
                if (truthy(description)) {
                    entry.set("description", copy(description));
                }
                if (field.info.nullable) {
                    entry.put("nullable", true);
                }
                fields.set(name, entry);
            }
        }
    }

    // -----------------------------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------------------------

    private static ObjectNode ref(String target) {
        ObjectNode ref = NODES.objectNode();
        ref.put("$ref", target);
        return ref;
    }

    /** A single type as itself, a union as an array. */
    private static JsonNode typeNode(List<JsonNode> types) {
        return types.size() == 1 ? copy(types.get(0)) : Js.array(types.stream().map(Js::copy).toList());
    }

    private static boolean isFalse(JsonNode node) {
        return node != null && node.isBoolean() && !node.booleanValue();
    }

    private static boolean all(JsonNode array, java.util.function.Predicate<JsonNode> test) {
        for (JsonNode n : array) {
            if (!test.test(n)) {
                return false;
            }
        }
        return true;
    }

    private static boolean any(JsonNode array, java.util.function.Predicate<JsonNode> test) {
        for (JsonNode n : array) {
            if (test.test(n)) {
                return true;
            }
        }
        return false;
    }

    /** {@code new Set([...a, ...b])} for the values {@code required} can hold. */
    private static void addUnique(List<JsonNode> list, JsonNode value) {
        boolean seen = value.isContainer() ? list.stream().anyMatch(v -> v == value) : list.contains(value);
        if (!seen) {
            list.add(value);
        }
    }

    private static List<String> keys(JsonNode node) {
        return entries(node).stream().map(Map.Entry::getKey).toList();
    }

    private static List<String> texts(JsonNode node) {
        List<String> out = new ArrayList<>();
        if (node != null && node.isArray()) {
            node.forEach(n -> {
                if (n.isString()) {
                    out.add(n.stringValue());
                }
            });
        }
        return out;
    }

    private static Map<String, Integer> defaultLimits() {
        Map<String, Integer> limits = new LinkedHashMap<>();
        limits.put("maxDepth", 10);
        limits.put("maxClauses", 100);
        limits.put("maxSetLength", 1000);
        return java.util.Collections.unmodifiableMap(limits);
    }

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> out = new ArrayList<>(a);
        out.addAll(b);
        return List.copyOf(out);
    }
}

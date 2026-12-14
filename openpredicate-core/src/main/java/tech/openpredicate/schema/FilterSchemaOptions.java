package tech.openpredicate.schema;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import tech.openpredicate.StrictJson;
import tools.jackson.databind.JsonNode;

/**
 * What {@link FilterSchemaGenerator} generates: the options of the Node generator's
 * {@code generateFilterSchema(resource, options)}, under the same names.
 *
 * <p>Nothing is validated here. The generator validates when it runs, in the order and with the
 * messages the Node generator uses, so an unknown profile or operator is refused at generation
 * rather than silently dropped. Instances are immutable.
 */
public final class FilterSchemaOptions {

    /**
     * The keys of a config file such as {@code examples/pet.open-predicate.config.json}: the option
     * names, plus where the CLI reads and writes. {@code out}, {@code capabilities} and {@code quiet}
     * are accepted and ignored, since nothing is written here.
     */
    static final List<String> CONFIG_KEYS = List.of(
            "resource", "id", "title", "profiles", "operators", "dropOperators", "shorthand",
            "maxFilterDepth", "limits", "pointer", "maxDepth", "include", "exclude",
            "descriptions", "out", "capabilities", "grammar", "quiet");

    private static final FilterSchemaOptions DEFAULTS = builder().build();

    final String id;
    final String title;
    final String source;
    final List<String> profiles;
    final List<String> operators;
    final List<String> dropOperators;
    final boolean shorthand;
    final Integer maxFilterDepth;
    final Map<String, JsonNode> limits;
    final String pointer;
    final Integer maxDepth;
    final String descriptions;
    final List<String> include;
    final List<String> exclude;
    final JsonNode grammar;

    private FilterSchemaOptions(Builder b) {
        this.id = b.id;
        this.title = b.title;
        this.source = b.source;
        this.profiles = b.profiles;
        this.operators = b.operators;
        this.dropOperators = b.dropOperators;
        this.shorthand = b.shorthand;
        this.maxFilterDepth = b.maxFilterDepth;
        this.limits = b.limits == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(b.limits));
        this.pointer = b.pointer;
        this.maxDepth = b.maxDepth;
        this.descriptions = b.descriptions;
        this.include = b.include;
        this.exclude = b.exclude;
        this.grammar = b.grammar == null ? null : b.grammar.deepCopy();
    }

    /** Every option at its default: the four default profiles, brief descriptions, no {@code $id}. */
    public static FilterSchemaOptions defaults() {
        return DEFAULTS;
    }

    public static Builder builder() {
        return new Builder();
    }

    /** A builder starting from these options. */
    public Builder toBuilder() {
        Builder b = new Builder();
        b.id = id;
        b.title = title;
        b.source = source;
        b.profiles = profiles;
        b.operators = operators;
        b.dropOperators = dropOperators;
        b.shorthand = shorthand;
        b.maxFilterDepth = maxFilterDepth;
        b.limits = limits == null ? null : new LinkedHashMap<>(limits);
        b.pointer = pointer;
        b.maxDepth = maxDepth;
        b.descriptions = descriptions;
        b.include = include;
        b.exclude = exclude;
        b.grammar = grammar;
        return b;
    }

    /** Reads a config file's options, with relative paths in it resolved against the working directory. */
    public static FilterSchemaOptions fromJson(JsonNode config) {
        return fromJson(config, Path.of(""));
    }

    /**
     * Reads the options from a config file such as {@code pet.open-predicate.config.json}, as the
     * Node generator's {@code --config} does: a misspelled key is refused rather than ignored, a
     * list may be a comma-separated string, and {@code resource} and {@code grammar} resolve
     * against {@code baseDirectory}, the config file's own directory. {@code resource} becomes the
     * {@link Builder#source source} named in the generated {@code $comment}.
     *
     * <p>One divergence: where the Node generator would carry a value of the wrong JSON type
     * through to its output (a numeric {@code title}, say), this throws instead.
     *
     * @throws IllegalArgumentException if the config is not an object, names an unknown key, or
     *     has a value of the wrong type
     */
    public static FilterSchemaOptions fromJson(JsonNode config, Path baseDirectory) {
        if (config == null || !config.isObject()) {
            throw new IllegalArgumentException("the config must contain a JSON object");
        }
        List<String> unknown = new ArrayList<>();
        for (String key : config.propertyNames()) {
            if (!CONFIG_KEYS.contains(key)) {
                unknown.add('"' + key + '"');
            }
        }
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("unknown key" + (unknown.size() > 1 ? "s " : " ") + String.join(", ", unknown)
                    + " in the config; it takes " + String.join(", ", CONFIG_KEYS));
        }
        Path base = baseDirectory.toAbsolutePath();
        Builder b = builder()
                .id(text(config, "id"))
                .title(text(config, "title"))
                .pointer(text(config, "pointer"))
                .descriptions(text(config, "descriptions"))
                .profiles(list(config, "profiles"))
                .operators(list(config, "operators"))
                .dropOperators(list(config, "dropOperators"))
                .include(list(config, "include"))
                .exclude(list(config, "exclude"))
                .maxFilterDepth(integer(config, "maxFilterDepth", "--max-filter-depth", 1))
                .maxDepth(integer(config, "maxDepth", "--max-depth", 0));
        // Only a literal false turns the shorthand off, as `options.shorthand !== false` does.
        JsonNode shorthand = config.get("shorthand");
        b.shorthand(shorthand == null || !shorthand.isBoolean() || shorthand.booleanValue());
        b.rawLimits(config.get("limits"));
        for (String key : List.of("resource", "grammar", "out", "capabilities")) {
            if (config.has(key) && !config.get(key).isString()) {
                throw new IllegalArgumentException("config key \"" + key + "\" must be a path, got " + Js.stringify(config.get(key), false));
            }
        }
        if (config.has("resource")) {
            b.source(base.resolve(config.get("resource").stringValue()).normalize().toString());
        }
        if (config.has("grammar")) {
            Path file = base.resolve(config.get("grammar").stringValue()).normalize();
            try {
                b.grammar(StrictJson.MAPPER.readTree(Files.readAllBytes(file)));
            } catch (IOException error) {
                throw new UncheckedIOException(error);
            }
        }
        return b.build();
    }

    private static String text(JsonNode config, String key) {
        JsonNode value = config.get(key);
        if (Js.nullish(value)) {
            return null;
        }
        if (!value.isString()) {
            throw new IllegalArgumentException("config key \"" + key + "\" must be a string, got " + Js.stringify(value, false));
        }
        return value.stringValue();
    }

    /** A list, or a comma-separated string of one; an empty string is no list at all. */
    private static List<String> list(JsonNode config, String key) {
        JsonNode value = config.get(key);
        if (Js.nullish(value)) {
            return null;
        }
        if (value.isString()) {
            List<String> items = new ArrayList<>();
            for (String item : value.stringValue().split(",", -1)) {
                String trimmed = Js.trim(item);
                if (!trimmed.isEmpty()) {
                    items.add(trimmed);
                }
            }
            return items.isEmpty() ? null : items;
        }
        if (value.isArray()) {
            List<String> items = new ArrayList<>();
            for (JsonNode item : value) {
                if (!item.isString()) {
                    throw new IllegalArgumentException("config key \"" + key + "\" must list strings, got " + Js.stringify(item, false));
                }
                items.add(item.stringValue());
            }
            return items;
        }
        throw new IllegalArgumentException("config key \"" + key + "\" must be a list, got " + Js.stringify(value, false));
    }

    /** {@code Number(v)}, which must come out an integer of at least {@code min}. */
    private static Integer integer(JsonNode config, String key, String flag, int min) {
        JsonNode value = config.get(key);
        if (value == null) {
            return null;
        }
        // A number, or a string that is not blank: Number() would also read true as 1 and "" as 0.
        double n = value.isNumber() ? value.doubleValue()
                : value.isString() && !Js.trim(value.stringValue()).isEmpty() ? Js.toNumber(value) : Double.NaN;
        if (Double.isNaN(n) || Double.isInfinite(n) || Math.floor(n) != n || n < min) {
            throw new IllegalArgumentException(flag + " must be an integer of " + min + " or more, got " + Js.stringify(value, false));
        }
        if (n > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(flag + " is too large: " + Js.stringify(value, false));
        }
        return (int) n;
    }

    /** {@code $id} of the generated schema, also the capability document's {@code filterSchema}. */
    public Optional<String> id() {
        return Optional.ofNullable(id);
    }

    public Optional<String> title() {
        return Optional.ofNullable(title);
    }

    public Optional<String> source() {
        return Optional.ofNullable(source);
    }

    public Optional<List<String>> profiles() {
        return Optional.ofNullable(profiles);
    }

    public Optional<List<String>> operators() {
        return Optional.ofNullable(operators);
    }

    public Optional<List<String>> dropOperators() {
        return Optional.ofNullable(dropOperators);
    }

    public boolean shorthand() {
        return shorthand;
    }

    public Optional<Integer> maxFilterDepth() {
        return Optional.ofNullable(maxFilterDepth);
    }

    /** The limits as given, each a JSON value; validated when the generator runs. */
    public Optional<Map<String, JsonNode>> limits() {
        return Optional.ofNullable(limits);
    }

    public Optional<String> pointer() {
        return Optional.ofNullable(pointer);
    }

    public Optional<Integer> maxDepth() {
        return Optional.ofNullable(maxDepth);
    }

    public Optional<String> descriptions() {
        return Optional.ofNullable(descriptions);
    }

    public Optional<List<String>> include() {
        return Optional.ofNullable(include);
    }

    public Optional<List<String>> exclude() {
        return Optional.ofNullable(exclude);
    }

    /** The grammar to generate against, when it is not the one this library ships. */
    public Optional<JsonNode> grammar() {
        return Optional.ofNullable(grammar).map(JsonNode::deepCopy);
    }

    /** Configures {@link FilterSchemaOptions}; every setter takes {@code null} as "not given". */
    public static final class Builder {
        private String id;
        private String title;
        private String source;
        private List<String> profiles;
        private List<String> operators;
        private List<String> dropOperators;
        private boolean shorthand = true;
        private Integer maxFilterDepth;
        private Map<String, JsonNode> limits;
        private String pointer;
        private Integer maxDepth;
        private String descriptions;
        private List<String> include;
        private List<String> exclude;
        private JsonNode grammar;

        private Builder() {}

        /** {@code $id} for the generated schema (recommended). */
        public Builder id(String id) {
            this.id = id;
            return this;
        }

        /** Title for the generated schema; by default the resource's title plus " — filter". */
        public Builder title(String title) {
            this.title = title;
            return this;
        }

        /** Where the resource schema came from, named in {@code $comment} when it has no {@code $id}. */
        public Builder source(String source) {
            this.source = source;
            return this;
        }

        /** The profiles offered; default core, strings, ranges, collections. Every profile is optional, core included (SPEC §2.1). */
        public Builder profiles(List<String> profiles) {
            this.profiles = copy(profiles);
            return this;
        }

        public Builder profiles(String... profiles) {
            return profiles(Arrays.asList(profiles));
        }

        /** Exactly these operators, intersected with the profiles. */
        public Builder operators(List<String> operators) {
            this.operators = copy(operators);
            return this;
        }

        public Builder operators(String... operators) {
            return operators(Arrays.asList(operators));
        }

        /** Everything the profiles imply, minus these. */
        public Builder dropOperators(List<String> dropOperators) {
            this.dropOperators = copy(dropOperators);
            return this;
        }

        public Builder dropOperators(String... dropOperators) {
            return dropOperators(Arrays.asList(dropOperators));
        }

        /** {@code false} drops the bare-scalar form: every constraint takes the object form. */
        public Builder shorthand(boolean shorthand) {
            this.shorthand = shorthand;
            return this;
        }

        /** The deepest filter the schema accepts; 1 is a flat filter. Unbounded by default. */
        public Builder maxFilterDepth(Integer maxFilterDepth) {
            this.maxFilterDepth = maxFilterDepth;
            return this;
        }

        /** {@code maxDepth}, {@code maxClauses} and {@code maxSetLength}, merged over SPEC.md §7's defaults. */
        public Builder limits(Map<String, ? extends Number> limits) {
            if (limits == null) {
                this.limits = null;
                return this;
            }
            this.limits = new LinkedHashMap<>();
            limits.forEach((k, v) -> this.limits.put(Objects.requireNonNull(k), number(v)));
            return this;
        }

        /** One limit, added to those already given. */
        public Builder limit(String name, long value) {
            if (limits == null) {
                limits = new LinkedHashMap<>();
            }
            limits.put(Objects.requireNonNull(name), number(value));
            return this;
        }

        /**
         * The limits as a JSON value, unvalidated, as the JS API takes them: the generator refuses
         * an unknown name or a value that is not a positive integer.
         */
        Builder rawLimits(JsonNode limits) {
            if (Js.nullish(limits)) {
                this.limits = null;
                return this;
            }
            this.limits = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> e : Js.entries(limits)) {
                this.limits.put(e.getKey(), e.getValue());
            }
            return this;
        }

        /** A JSON Pointer to the subschema of the input to treat as the resource. */
        public Builder pointer(String pointer) {
            this.pointer = pointer;
            return this;
        }

        /** How far to descend into nested objects; default 3. */
        public Builder maxDepth(Integer maxDepth) {
            this.maxDepth = maxDepth;
            return this;
        }

        /** {@code all}, {@code brief} (the default) or {@code none}. */
        public Builder descriptions(String descriptions) {
            this.descriptions = descriptions;
            return this;
        }

        /** Exactly these paths; nested ones may be named without their parent. */
        public Builder include(List<String> include) {
            this.include = copy(include);
            return this;
        }

        public Builder include(String... include) {
            return include(Arrays.asList(include));
        }

        /** Paths, or path prefixes ending in {@code *}, to leave out. */
        public Builder exclude(List<String> exclude) {
            this.exclude = copy(exclude);
            return this;
        }

        public Builder exclude(String... exclude) {
            return exclude(Arrays.asList(exclude));
        }

        /** A grammar other than the one {@link tech.openpredicate.Grammar} ships. */
        public Builder grammar(JsonNode grammar) {
            this.grammar = grammar;
            return this;
        }

        public FilterSchemaOptions build() {
            return new FilterSchemaOptions(this);
        }

        private static List<String> copy(List<String> list) {
            if (list == null) {
                return null;
            }
            for (String item : list) {
                Objects.requireNonNull(item, "list element");
            }
            return List.copyOf(list);
        }

        private static JsonNode number(Number value) {
            Objects.requireNonNull(value, "limit value");
            if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
                long v = value.longValue();
                // As a parser reads it: an int where it fits, so the result equals a parsed document.
                return v == (int) v ? Js.NODES.numberNode((int) v) : Js.NODES.numberNode(v);
            }
            if (value instanceof java.math.BigDecimal d) {
                return Js.NODES.numberNode(d);
            }
            if (value instanceof java.math.BigInteger i) {
                return Js.NODES.numberNode(i);
            }
            return Js.NODES.numberNode(value.doubleValue());
        }
    }
}

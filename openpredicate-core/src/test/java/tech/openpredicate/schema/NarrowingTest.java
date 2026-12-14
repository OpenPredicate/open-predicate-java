package tech.openpredicate.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.networknt.schema.Schema;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Everything a generated schema accepts, the published grammar also accepts: the soundness property
 * that makes generation safe. It is quantified over every filter, so it is checked by sampling the
 * generated schema's own vocabulary, with a port of the specification's tests/fuzz.mjs.
 */
class NarrowingTest {

    private static final int SEED = 20260909;
    private static final int SAMPLES = 5000;

    static Stream<Arguments> targets() {
        JsonNode pet = FilterSchemaGeneratorTest.PET;
        return Stream.of(
                Arguments.of("pet", FilterSchemaGeneratorTest.GENERATED.schema()),
                Arguments.of("pet, core profile only", generate(pet, FilterSchemaOptions.builder().profiles("core"))),
                Arguments.of("a recursive resource", generate(FilterSchemaGeneratorTest.RECURSIVE_RESOURCE, FilterSchemaOptions.builder().maxDepth(2))),
                Arguments.of("pet, operators dropped", generate(pet, FilterSchemaOptions.builder().dropOperators("$contains", "$exists", "$regex"))),
                Arguments.of("pet, no shorthand", generate(pet, FilterSchemaOptions.builder().shorthand(false))),
                Arguments.of("pet, logical nesting capped", generate(pet, FilterSchemaOptions.builder().maxFilterDepth(2))),
                Arguments.of("pet, every profile", generate(pet, FilterSchemaOptions.builder()
                        .profiles("core", "strings", "regex", "ranges", "types", "collections", "refs", "text"))));
    }

    private static JsonNode generate(JsonNode resource, FilterSchemaOptions.Builder options) {
        return FilterSchemaGenerator.generateFilterSchema(resource, options.build()).schema();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("targets")
    void everythingTheGeneratedSchemaAcceptsTheGrammarAlsoAccepts(String label, JsonNode schema) {
        Schema accepts = Schemas.compile(schema);
        Sampler next = new Sampler(schema, SEED);
        Set<String> covered = new TreeSet<>();
        int accepted = 0;
        for (int i = 0; i < SAMPLES; i++) {
            JsonNode filter = next.sample();
            if (!accepts.validate(filter).isEmpty()) {
                continue;
            }
            accepted++;
            operatorsUsed(filter, covered);
            if (!Schemas.GRAMMAR.validate(filter).isEmpty()) {
                fail(label + ": accepted by the generated schema, rejected by the grammar:\n" + filter + "\n"
                        + Schemas.GRAMMAR.validate(filter));
            }
        }
        // A sampler that lands outside the schema every time, or never reaches an operator, would
        // pass the loop above without testing anything.
        assertTrue(accepted > SAMPLES / 10, label + ": only " + accepted + "/" + SAMPLES + " samples were accepted");
        Set<String> unreached = operatorsIn(schema, new TreeSet<>());
        unreached.removeAll(covered);
        assertEquals(Set.of(), unreached, label + ": no accepted sample exercised these");
    }

    /** Every operator named anywhere in a generated schema's constraint objects. */
    static Set<String> operatorsIn(JsonNode node, Set<String> found) {
        if (node == null || !(node.isObject() || node.isArray())) {
            return found;
        }
        if (node.isObject() && node.get("properties") instanceof ObjectNode props) {
            for (String key : props.propertyNames()) {
                if (key.startsWith("$") && !key.startsWith("$$")) {
                    found.add(key);
                }
            }
        }
        for (JsonNode value : node) {
            operatorsIn(value, found);
        }
        return found;
    }

    /** Every operator a filter uses. */
    static void operatorsUsed(JsonNode filter, Set<String> into) {
        if (filter.isArray()) {
            filter.forEach(item -> operatorsUsed(item, into));
        } else if (filter.isObject()) {
            for (Map.Entry<String, JsonNode> e : filter.properties()) {
                if (e.getKey().startsWith("$") && !e.getKey().startsWith("$$")) {
                    into.add(e.getKey());
                }
                operatorsUsed(e.getValue(), into);
            }
        }
    }

    /**
     * tests/fuzz.mjs: mostly-conformant filters built from one generated schema's vocabulary, which
     * steps over minProperties, the item bounds, uniqueItems and the dependency keywords on purpose,
     * since those are the keywords a generator drops silently.
     */
    static final class Sampler {
        private static final JsonNodeFactory F = JsonNodeFactory.instance;
        private static final Map<String, List<String>> BY_FORMAT = Map.of(
                "date", List.of("2020-01-01", "2024-06-15", "1999-12-31", "not-a-date"),
                "date-time", List.of("2024-01-01T00:00:00Z", "2020-06-15T12:30:00Z", "nope"),
                "time", List.of("12:00:00", "23:59:59"),
                "uuid", List.of("6f9619ff-8b86-d011-b42d-00c04fc964ff", "00000000-0000-0000-0000-000000000000", "abc"),
                "email", List.of("vet@example.com"),
                "uri", List.of("https://example.com/a"),
                "duration", List.of("P1Y"));
        private static final List<String> STRINGS = List.of(
                "Fido", "rabies", "cat", "available", "adopt-", "%amsterdam%", "^Fi", "x", "", "i", "m", "s", "im", "ims");
        private static final List<JsonNode> FOREIGN = List.of(
                F.stringNode("Available"), F.stringNode("unicorn"), F.numberNode(42), F.booleanNode(true), F.nullNode());
        private static final Set<String> RECURSIVE = Set.of("$and", "$or", "$nor", "$not", "$some", "$every");
        private static final int MAX_DEPTH = 4;

        private final JsonNode schema;
        private int state;

        Sampler(JsonNode schema, int seed) {
            this.schema = schema;
            this.state = seed;
        }

        /** mulberry32, as fuzz.mjs uses it. */
        private double rand() {
            state += 0x6d2b79f5;
            int t = (state ^ (state >>> 15)) * (1 | state);
            t = (t + ((t ^ (t >>> 7)) * (61 | t))) ^ t;
            return ((t ^ (t >>> 14)) & 0xFFFFFFFFL) / 4294967296.0;
        }

        private <T> T pick(List<T> list) {
            return list.get((int) Math.floor(rand() * list.size()));
        }

        private boolean chance(double p) {
            return rand() < p;
        }

        JsonNode sample() {
            return sample(schema, 0);
        }

        private JsonNode deref(JsonNode node) {
            JsonNode cur = node;
            for (int hops = 0; cur != null && cur.isObject() && cur.path("$ref").isString(); hops++) {
                if (hops > 8) {
                    return null;
                }
                String ref = cur.get("$ref").stringValue();
                cur = ref.equals("#") ? schema : schema.path("$defs").get(ref.replace("#/$defs/", ""));
            }
            return cur;
        }

        private JsonNode sample(JsonNode node, int depth) {
            JsonNode s = deref(node);
            if (s == null || !s.isObject()) {
                return pick(FOREIGN);
            }
            if (s.has("const")) {
                return s.get("const");
            }
            if (s.path("enum").isArray()) {
                List<JsonNode> values = new ArrayList<>();
                s.get("enum").forEach(values::add);
                return chance(0.9) ? pick(values) : pick(FOREIGN);
            }
            if (s.has("if") && (s.has("then") || s.has("else"))) {
                ObjectNode merged = ((ObjectNode) s).deepCopy();
                merged.remove(List.of("if", "then", "else"));
                List<JsonNode> branches = new ArrayList<>();
                for (String k : List.of("then", "else")) {
                    if (s.has(k)) {
                        branches.add(s.get(k));
                    }
                }
                JsonNode branch = deref(pick(branches));
                if (branch instanceof ObjectNode b) {
                    merged.setAll(b);
                }
                return sample(merged, depth);
            }
            if (s.path("anyOf").isArray()) {
                ObjectNode merged = ((ObjectNode) s).deepCopy();
                merged.remove("anyOf");
                List<JsonNode> branches = new ArrayList<>();
                s.get("anyOf").forEach(branches::add);
                JsonNode branch = deref(pick(branches));
                if (branch instanceof ObjectNode b) {
                    merged.setAll(b);
                }
                return sample(merged, depth);
            }
            List<String> types = new ArrayList<>();
            if (s.path("type").isArray()) {
                s.get("type").forEach(t -> types.add(t.stringValue()));
            } else if (s.path("type").isString()) {
                types.add(s.get("type").stringValue());
            } else {
                types.add("object");
            }
            String type = pick(types);
            switch (type) {
                case "null":
                    return F.nullNode();
                case "boolean":
                    return F.booleanNode(chance(0.5));
                case "integer":
                case "number": {
                    double lo = number(s, "minimum", "exclusiveMinimum", 0);
                    double hi = number(s, "maximum", "exclusiveMaximum", lo + 100);
                    double v = pick(List.of(lo, hi, (lo + hi) / 2, lo - 1, hi + 1, 3.5));
                    if (type.equals("integer")) {
                        v = Math.round(v);
                    }
                    return v == Math.rint(v) ? F.numberNode((long) v) : F.numberNode(v);
                }
                case "string": {
                    List<String> pool = s.has("format") ? BY_FORMAT.getOrDefault(s.get("format").stringValue(), STRINGS) : STRINGS;
                    if (s.has("pattern")) {
                        Pattern rx = Pattern.compile(s.get("pattern").stringValue());
                        List<String> matching = pool.stream().filter(v -> rx.matcher(v).find()).toList();
                        if (!matching.isEmpty()) {
                            pool = matching;
                        }
                    }
                    return F.stringNode(pick(pool));
                }
                case "array": {
                    int min = s.path("minItems").asInt(0);
                    int max = Math.max(s.has("maxItems") ? s.get("maxItems").intValue() : min + 2, min);
                    int n = min + (int) Math.floor(rand() * (max - min + 1));
                    // Step outside the declared cardinality now and then.
                    if (chance(0.08)) {
                        n = Math.max(0, n + (chance(0.5) ? 1 : -1));
                    }
                    ArrayNode items = F.arrayNode();
                    for (int i = 0; i < n; i++) {
                        items.add(sample(s.has("items") ? s.get("items") : F.objectNode(), depth + 1));
                    }
                    // Same for uniqueItems, which $in and $hasAll both carry.
                    if (items.size() > 1 && chance(0.15)) {
                        items.set(1, items.get(0));
                    }
                    return items;
                }
                default: {
                    JsonNode props = s.has("properties") ? s.get("properties") : F.objectNode();
                    List<String> names = List.copyOf(props.propertyNames());
                    if (names.isEmpty()) {
                        return chance(0.5) ? F.objectNode() : F.objectNode().put("vaccine", "rabies");
                    }
                    List<String> usable = depth >= MAX_DEPTH ? names.stream().filter(k -> !RECURSIVE.contains(k)).toList() : names;
                    List<String> from = !usable.isEmpty() ? usable : names.stream().filter(k -> k.equals("$not")).toList();
                    if (from.isEmpty()) {
                        return F.objectNode();
                    }
                    // Deliberately blind to minProperties and the dependency keywords.
                    int k = 1 + (int) Math.floor(rand() * Math.min(3, from.size()));
                    if (chance(0.05)) {
                        k = 0;
                    }
                    List<String> shuffled = new ArrayList<>(from);
                    for (int i = shuffled.size() - 1; i > 0; i--) {
                        int j = (int) Math.floor(rand() * (i + 1));
                        String tmp = shuffled.get(i);
                        shuffled.set(i, shuffled.get(j));
                        shuffled.set(j, tmp);
                    }
                    ObjectNode out = F.objectNode();
                    for (String key : shuffled.subList(0, k)) {
                        out.set(key, sample(props.get(key), depth + 1));
                    }
                    return out;
                }
            }
        }

        private static double number(JsonNode s, String first, String second, double otherwise) {
            if (s.has(first)) {
                return s.get(first).doubleValue();
            }
            return s.has(second) ? s.get(second).doubleValue() : otherwise;
        }
    }
}

package tech.openpredicate.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tech.openpredicate.FilterValidator;
import tech.openpredicate.Spec;
import tech.openpredicate.StrictJson;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The port against the original: the specification's own {@code tools/generate-filter-schema.mjs}
 * runs, under Node, over the same corpus, and for every case the two agree on the schema and the
 * capability document (byte for byte, as the CLI writes them), on the warnings, and on the error
 * when there is one.
 *
 * <p>The corpus is tests/generator.test.mjs's resources and option sets, the hand-written
 * resources in {@code corpus.json} that reach the branches those do not, each crossed with every
 * option set, the config-file forms, and {@value #RANDOM} seeded random resources with random
 * options. Every schema the two agree on must also be a valid 2020-12 schema that
 * {@link FilterValidator} accepts.
 *
 * <p>Needs {@code node} (20.10 or later) on the PATH. Locally the test is skipped without it; on
 * CI ({@code $CI} set) a missing Node fails the build instead, so the comparison cannot quietly stop running.
 */
class DifferentialTest {

    private static final int RANDOM = 1000;
    private static final long SEED = 20261212L;
    private static final JsonNodeFactory F = JsonNodeFactory.instance;

    record Case(String label, JsonNode resource, ObjectNode options, Path config) {}

    @TestFactory
    Stream<DynamicTest> javaAndNodeAgree(@TempDir Path dir) throws Exception {
        String node = node();
        List<Case> cases = corpus(dir);

        ArrayNode input = F.arrayNode();
        for (Case c : cases) {
            ObjectNode item = input.addObject();
            item.set("resource", c.resource());
            if (c.config() != null) {
                item.put("config", c.config().toString());
            } else {
                item.set("options", c.options());
            }
        }
        Path casesFile = dir.resolve("cases.json");
        Path resultsFile = dir.resolve("results.json");
        Files.writeString(casesFile, Js.stringify(input, false), StandardCharsets.UTF_8);
        Path harness = dir.resolve("run-generator.mjs");
        try (InputStream in = DifferentialTest.class.getResourceAsStream("run-generator.mjs")) {
            Files.copy(in, harness);
        }
        Process process = new ProcessBuilder(node, harness.toString(),
                Spec.path("tools", "generate-filter-schema.mjs").toString(), casesFile.toString(), resultsFile.toString())
                .redirectErrorStream(true).start();
        String log = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(120, TimeUnit.SECONDS), "node timed out");
        assertEquals(0, process.exitValue(), log);
        JsonNode results = StrictJson.parse(Files.readAllBytes(resultsFile));
        assertEquals(cases.size(), results.size());

        long agreedOk = 0;
        java.util.Set<String> messages = new java.util.TreeSet<>();
        for (JsonNode r : results) {
            agreedOk += r.get("ok").booleanValue() ? 1 : 0;
            if (!r.get("ok").booleanValue()) {
                messages.add(r.get("name").stringValue() + ": " + r.get("error").stringValue().replaceAll("\"[^\"]*\"", "\"…\""));
            }
        }
        System.out.println("DifferentialTest: " + cases.size() + " cases, " + agreedOk + " generate, "
                + (cases.size() - agreedOk) + " throw in Node, " + messages.size() + " distinct errors:");
        messages.forEach(m -> System.out.println("  " + m));
        // A corpus that mostly throws compares error messages and little else.
        assertTrue(agreedOk > cases.size() / 2, agreedOk + " of " + cases.size() + " cases generate");

        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
        Schema meta = registry.getSchema(SchemaLocation.of("https://json-schema.org/draft/2020-12/schema"));
        List<DynamicTest> tests = new ArrayList<>();
        for (int i = 0; i < cases.size(); i++) {
            Case c = cases.get(i);
            JsonNode expected = results.get(i);
            tests.add(DynamicTest.dynamicTest(i + ": " + c.label(), () -> compare(c, expected, meta)));
        }
        return tests.stream();
    }

    private static void compare(Case c, JsonNode expected, Schema meta) {
        FilterSchemaGenerator.Result actual;
        try {
            FilterSchemaOptions options = c.config() != null
                    ? FilterSchemaOptions.fromJson(StrictJson.parse(Files.readAllBytes(c.config())), c.config().getParent())
                    : api(c.options());
            actual = FilterSchemaGenerator.generateFilterSchema(c.resource(), options);
        } catch (RuntimeException | IOException error) {
            if (expected.get("ok").booleanValue()) {
                throw new AssertionError("Java threw where Node generated: " + error, error);
            }
            // The generator's own errors carry the same message. A TypeError or URIError is the
            // runtime's, and only has to be an error on both sides.
            if (expected.get("name").stringValue().equals("Error")) {
                assertEquals(expected.get("error").stringValue(), error.getMessage());
            }
            return;
        }
        if (!expected.get("ok").booleanValue()) {
            fail("Node threw " + expected.get("name").stringValue() + " \"" + expected.get("error").stringValue()
                    + "\" where Java generated");
        }
        String schema = expected.get("schema").stringValue();
        String capabilities = expected.get("capabilities").stringValue();
        // JSON-equal first, numbers by value, for a readable failure; then byte for byte.
        assertTrue(sameJson(StrictJson.parse(schema), actual.schema()), "schema differs");
        assertTrue(sameJson(StrictJson.parse(capabilities), actual.capabilities()), "capability document differs");
        assertEquals(schema, FilterSchemaGenerator.toJson(actual.schema()));
        assertEquals(capabilities, FilterSchemaGenerator.toJson(actual.capabilities()));
        List<String> warnings = new ArrayList<>();
        expected.get("warnings").forEach(w -> warnings.add(w.stringValue()));
        assertEquals(warnings, actual.warnings());

        // A valid resource schema yields a valid 2020-12 schema, which FilterValidator compiles and
        // uses. An invalid one (the corpus has some on purpose) is copied through by both.
        if (meta.validate(c.resource()).isEmpty()) {
            VALID_INPUTS.incrementAndGet();
            assertEquals(List.of(), meta.validate(actual.schema()), "not a valid 2020-12 schema");
            FilterValidator validator = FilterValidator.builder().filterSchema(actual.schema()).capabilities(actual.capabilities()).build();
            validator.validate(StrictJson.parse("{\"$and\": [{}]}"));
        }
    }

    private static final java.util.concurrent.atomic.AtomicInteger VALID_INPUTS = new java.util.concurrent.atomic.AtomicInteger();

    @org.junit.jupiter.api.AfterAll
    static void report() {
        System.out.println("DifferentialTest: " + VALID_INPUTS.get() + " generated schemas from valid resources were meta-validated and compiled");
    }

    static boolean sameJson(JsonNode a, JsonNode b) {
        return a.equals((x, y) -> x.isNumber() && y.isNumber()
                ? Double.compare(x.doubleValue(), y.doubleValue())
                : x.equals(y) ? 0 : 1, b);
    }

    /** The JS API's options object, as {@code generateFilterSchema(resource, options)} takes it. */
    static FilterSchemaOptions api(JsonNode o) {
        FilterSchemaOptions.Builder b = FilterSchemaOptions.builder()
                .id(text(o, "id")).title(text(o, "title")).source(text(o, "source")).pointer(text(o, "pointer"))
                .descriptions(text(o, "descriptions"))
                .profiles(list(o, "profiles")).operators(list(o, "operators")).dropOperators(list(o, "dropOperators"))
                .include(list(o, "include")).exclude(list(o, "exclude"))
                .shorthand(!(o.has("shorthand") && o.get("shorthand").isBoolean() && !o.get("shorthand").booleanValue()))
                .maxFilterDepth(o.has("maxFilterDepth") ? o.get("maxFilterDepth").intValue() : null)
                .maxDepth(o.has("maxDepth") ? o.get("maxDepth").intValue() : null);
        if (o.has("limits")) {
            // Raw, as the API takes them: the generator validates them.
            b.rawLimits(o.get("limits"));
        }
        return b.build();
    }

    private static String text(JsonNode o, String key) {
        return o.has(key) && !o.get(key).isNull() ? o.get(key).stringValue() : null;
    }

    private static List<String> list(JsonNode o, String key) {
        if (!o.has(key) || o.get(key).isNull()) {
            return null;
        }
        List<String> out = new ArrayList<>();
        o.get(key).forEach(n -> out.add(n.stringValue()));
        return out;
    }

    static List<Case> corpus(Path dir) throws IOException {
        JsonNode corpus;
        try (InputStream in = DifferentialTest.class.getResourceAsStream("corpus.json")) {
            corpus = StrictJson.parse(in.readAllBytes());
        }
        List<Case> cases = new ArrayList<>();
        List<Map.Entry<String, JsonNode>> resources = new ArrayList<>();
        resources.add(Map.entry("pet", Spec.json("examples", "pet.schema.json")));
        corpus.get("resources").properties().forEach(resources::add);

        List<JsonNode> optionSets = new ArrayList<>();
        corpus.get("options").get("everywhere").forEach(optionSets::add);
        corpus.get("options").get("errors").forEach(optionSets::add);
        for (Map.Entry<String, JsonNode> resource : resources) {
            for (JsonNode options : optionSets) {
                cases.add(new Case(resource.getKey() + " " + Js.stringify(options, false), resource.getValue(), (ObjectNode) options, null));
            }
        }

        int n = 0;
        for (JsonNode config : corpus.get("options").get("configs")) {
            for (String name : List.of("pet", "composed", "kitchen", "untitled")) {
                JsonNode resource = resources.stream().filter(e -> e.getKey().equals(name)).findFirst().orElseThrow().getValue();
                Path file = dir.resolve("config-" + n++).resolve("open-predicate.config.json");
                Files.createDirectories(file.getParent());
                Files.writeString(file, Js.stringify(config, true), StandardCharsets.UTF_8);
                cases.add(new Case(name + " --config " + Js.stringify(config, false), resource, null, file));
            }
        }

        RandomResources random = new RandomResources(SEED);
        for (int i = 0; i < RANDOM; i++) {
            // Round-tripped through text, as Node receives it.
            JsonNode resource = StrictJson.parse(Js.stringify(random.resource(), false));
            ObjectNode options = (ObjectNode) StrictJson.parse(Js.stringify(random.options(resource), false));
            cases.add(new Case("random #" + i + " " + Js.stringify(options, false), resource, options, null));
        }
        return cases;
    }

    /** The node executable, or the test is skipped (locally) or failed (on CI). */
    static String node() {
        String node = System.getenv().getOrDefault("NODE", "node");
        String version;
        try {
            Process p = new ProcessBuilder(node, "--version").redirectErrorStream(true).start();
            version = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (!p.waitFor(30, TimeUnit.SECONDS) || p.exitValue() != 0) {
                version = null;
            }
        } catch (IOException | InterruptedException error) {
            version = null;
        }
        String reason = "no Node.js at \"" + node + "\": the differential test against tools/generate-filter-schema.mjs needs node 20.10+ on the PATH (or $NODE)";
        if (version == null && System.getenv("CI") != null) {
            fail(reason);
        }
        Assumptions.assumeTrue(version != null, reason);
        return node;
    }
}

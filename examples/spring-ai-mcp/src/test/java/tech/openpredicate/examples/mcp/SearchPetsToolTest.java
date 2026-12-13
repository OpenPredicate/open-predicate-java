package tech.openpredicate.examples.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import tech.openpredicate.StrictJson;
import tech.openpredicate.spring.boot.SearchResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The server over Streamable HTTP, driven by the MCP Java SDK's own client: the tool carries the
 * generated schema verbatim, the calls of open-predicate-python's examples/fastmcp/demo.py get the
 * same answers, every rejection is an {@code isError} result naming its §8 condition, and
 * {@code internalNotes} is never returned.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PostgresContainer.class)
class SearchPetsToolTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @LocalServerPort
    int port;

    @Autowired
    SearchResource<Pet> pets;

    McpSyncClient client;

    @BeforeEach
    void connect() {
        client = McpClient.sync(HttpClientStreamableHttpTransport.builder("http://localhost:" + port).endpoint("/mcp").build())
                .build();
        client.initialize();
    }

    @AfterEach
    void disconnect() {
        client.closeGracefully();
    }

    @Test
    void theToolSchemaIsTheGeneratedSchemaVerbatim() {
        List<Tool> tools = client.listTools().tools();
        assertThat(tools).extracting(Tool::name).containsExactly("search_pets");
        Tool tool = tools.get(0);

        JsonNode generated = pets.filterSchema().orElseThrow();
        JsonNode inputSchema = tree(tool.inputSchema());
        assertThat(inputSchema.get("properties").get("filter")).isEqualTo(tree(generated));
        assertThat(inputSchema.at("/properties/filter/$id").asString()).isEqualTo("https://api.example.com/schemas/pet.filter.json");
        assertThat(inputSchema.at("/properties/filter/properties/$and/items/$ref").asString()).isEqualTo("#");

        // Everything else in the input schema is the envelope, exactly.
        Map<String, Object> envelope = new LinkedHashMap<>(tool.inputSchema());
        @SuppressWarnings("unchecked")
        Map<String, Object> properties = new LinkedHashMap<>((Map<String, Object>) envelope.get("properties"));
        properties.remove("filter");
        envelope.put("properties", properties);
        assertThat(tree(envelope)).isEqualTo(parse("""
                {"type": "object",
                 "properties": {"limit": {"type": "integer", "minimum": 1, "maximum": 50, "default": 20}},
                 "required": ["filter"],
                 "additionalProperties": false}"""));

        assertThat(tool.description()).contains("https://openpredicate.tech/llms.txt", "JSON Pointer");
    }

    @Test
    void theGeneratedSchemaIsTheSpecificationsExample() throws IOException {
        Path examples = specRoot().resolve("examples");
        assertThat(parse(Files.readString(Path.of("src/main/resources/pet.schema.json"))))
                .as("src/main/resources/pet.schema.json has drifted from the specification's examples/pet.schema.json")
                .isEqualTo(parse(Files.readString(examples.resolve("pet.schema.json"))));
        assertThat(tree(pets.filterSchema().orElseThrow())).isEqualTo(parse(Files.readString(examples.resolve("pet.filter.json"))));
    }

    @Test
    void availableCatsAndDogsBornSince2019() {
        assertThat(names(found(call("""
                {"$and": [{"status": "available"}, {"species": {"$in": ["cat", "dog"]}}, {"born": {"$gte": "2019-01-01"}}]}"""))))
                .containsExactly("Ada", "Juno");
    }

    @Test
    void aSingleVaccinationThatIsRabiesWithABoosterDueBefore2026() {
        assertThat(names(found(call("""
                {"vaccinations": {"$some": {"vaccine": "rabies", "boosterDue": {"$lt": "2026-01-01"}}}}"""))))
                .containsExactly("Ada", "Bruno", "Mira", "Rex");
    }

    @Test
    void aMicrochipThatIsNullIsNotOneThatWasNeverRecorded() {
        // §4.2: Otto and Rex have no microchip; Juno's is not recorded. The response shows what the filter saw.
        List<JsonNode> unrecorded = found(call("""
                {"microchip": {"$exists": false}}"""));
        assertThat(names(unrecorded)).containsExactly("Juno");
        assertThat(unrecorded.get(0).has("microchip")).isFalse();
        assertThat(unrecorded.get(0).has("microchipRecorded")).isFalse();
        List<JsonNode> none = found(call("""
                {"microchip": {"$isNull": true}}"""));
        assertThat(names(none)).containsExactly("Otto", "Rex");
        assertThat(none.get(0).get("microchip").isNull()).isTrue();
    }

    @Test
    void aNullInTheArgumentsArrivesAsNull() {
        // Spring AI's own mapper would drop it, and {"microchip": null, "species": "dog"} would be every dog.
        assertThat(names(found(call("""
                {"microchip": null, "species": "dog"}""")))).containsExactly("Rex");
        assertThat(names(found(call("""
                {"microchip": {"$in": [null, "CHIP-0001"]}}""")))).containsExactly("Ada", "Otto", "Rex");
    }

    @ParameterizedTest(name = "{0} is {1} at {2}")
    @CsvSource(delimiter = '|', textBlock = """
            {"name": {"$eqq": "Ada"}}                 | malformed-query      | /filter/name/$eqq
            {"name": {"$regex": "^A"}}                | unsupported-operator | /filter/name/$regex
            {"internalNotes": {"$contains": "Pip"}}   | unknown-field        | /filter/internalNotes
            {"status": "Available"}                   | invalid-operand      | /filter/status
            """)
    void aRejectionIsAnIsErrorResultCarryingTheProblem(String filter, String condition, String pointer) {
        JsonNode problem = rejected(call(filter));
        assertThat(problem.get("type").asString()).isEqualTo("https://openpredicate.tech/problems/" + condition);
        assertThat(problem.get("pointer").asString()).isEqualTo(pointer);
        assertThat(problem.get("status").asInt()).isEqualTo(400);
        assertThat(problem.get("title").asString()).isNotBlank();
        assertThat(problem.get("detail").asString()).isNotBlank();
        if (condition.equals("unknown-field")) {
            assertThat(strings(problem.get("queryableFields"))).contains("name", "status").doesNotContain("internalNotes");
        }
        if (condition.equals("invalid-operand")) {
            assertThat(strings(problem.get("accepted"))).containsExactly("available", "pending", "sold");
        }
    }

    @Test
    void internalNotesAreNeverReturned() {
        CallToolResult result = call(Map.of("filter", filter("""
                {"name": {"$startsWith": ""}}"""), "limit", 50));
        List<JsonNode> found = found(result);
        assertThat(names(found)).containsExactly("Ada", "Bruno", "Juno", "Mira", "Nadia", "Otto", "Pip", "Rex");
        for (JsonNode pet : found) {
            assertThat(pet.propertyNames()).isSubsetOf(pets.responseFields()).doesNotContain("internalNotes");
        }
        assertThat(text(result)).doesNotContain("internalNotes", "Bonded with Pip");
        assertThat(tree(result.structuredContent()).toString()).doesNotContain("internalNotes", "Bonded with Pip");
        assertThat(found.get(0).at("/shelter/city").asString()).isEqualTo("Athens");
    }

    @Test
    void limitBoundsTheResult() {
        assertThat(names(found(call(Map.of("filter", filter("{\"status\": {\"$ne\": \"sold\"}}"), "limit", 2)))))
                .containsExactly("Ada", "Juno");
        for (Object limit : List.of(0, 51, 2.5, "10")) {
            assertThat(rejected(call(Map.of("filter", filter("{\"name\": \"Ada\"}"), "limit", limit))).get("pointer").asString())
                    .as("limit %s", limit).isEqualTo("/limit");
        }
    }

    @Test
    void argumentsOutsideTheSchemaAreRejected() {
        assertThat(rejected(call(Map.of())).get("pointer").asString()).isEqualTo("/filter");
        assertThat(rejected(call(Map.of("filter", filter("{\"name\": \"Ada\"}"), "sort", "name"))).get("pointer").asString())
                .isEqualTo("/sort");
        assertThat(rejected(call(Map.of("filter", filter("{}")))).get("type").asString())
                .isEqualTo("https://openpredicate.tech/problems/malformed-query");
    }

    // -- helpers ---------------------------------------------------------------------------------

    CallToolResult call(String filter) {
        return call(Map.of("filter", filter(filter)));
    }

    CallToolResult call(Map<String, Object> arguments) {
        return client.callTool(new CallToolRequest("search_pets", arguments));
    }

    static Object filter(String json) {
        return JSON.readValue(json, Object.class);
    }

    static List<JsonNode> found(CallToolResult result) {
        assertThat(result.isError()).as("isError, with %s", text(result)).isFalse();
        JsonNode body = parse(text(result));
        assertThat(tree(result.structuredContent())).isEqualTo(body);
        List<JsonNode> out = new ArrayList<>();
        body.get("data").forEach(out::add);
        return out;
    }

    static JsonNode rejected(CallToolResult result) {
        assertThat(result.isError()).as("isError, with %s", text(result)).isTrue();
        return parse(text(result));
    }

    static String text(CallToolResult result) {
        assertThat(result.content()).hasSize(1);
        return ((TextContent) result.content().get(0)).text();
    }

    static List<String> names(List<JsonNode> pets) {
        return pets.stream().map(p -> p.get("name").asString()).toList();
    }

    static List<String> strings(JsonNode array) {
        assertThat(array).isNotNull();
        List<String> out = new ArrayList<>();
        array.forEach(v -> out.add(v.asString()));
        return out;
    }

    /** A JSON value as a tree, by way of its text, so that both sides of a comparison are read the same way. */
    static JsonNode tree(Object value) {
        return parse(JSON.writeValueAsString(value));
    }

    static JsonNode parse(String json) {
        return StrictJson.parse(json);
    }

    static Path specRoot() {
        String configured = System.getenv("OPENPREDICATE_SPEC");
        if (configured == null || configured.isBlank()) {
            configured = System.getProperty("openpredicate.spec", "../../../open-predicate");
        }
        Path root = Path.of(configured).toAbsolutePath().normalize();
        if (!Files.exists(root.resolve("SPEC.md"))) {
            throw new IllegalStateException(root + " is not a checkout of OpenPredicate/open-predicate: set OPENPREDICATE_SPEC");
        }
        return root;
    }
}

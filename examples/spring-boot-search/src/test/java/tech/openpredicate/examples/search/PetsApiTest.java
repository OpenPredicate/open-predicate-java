package tech.openpredicate.examples.search;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import tech.openpredicate.StrictJson;
import tools.jackson.databind.JsonNode;

/**
 * The API over HTTP, as a client sees it: the search endpoint declared in application.yaml, its
 * capability document and filter schema, and the application's own {@code /pets/stats}, which
 * takes the same filter and rejects it the same way.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PostgresContainer.class)
class PetsApiTest {

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @LocalServerPort
    int port;

    @Test
    void searchesPagesAndSorts() {
        Response found = post("/pets/search?sort=name", """
                {"filter": {"status": "available"}}""");
        assertThat(found.status()).isEqualTo(200);
        assertThat(names(found.body())).containsExactly("Ada", "Juno", "Otto", "Pip");
        assertThat(found.body().at("/page/totalElements").asInt()).isEqualTo(4);
        assertThat(found.link()).isEqualTo("</pets/capabilities>; rel=\"describedby\"");

        Response second = post("/pets/search?sort=name&size=2&page=1", """
                {"filter": {"status": "available"}}""");
        assertThat(names(second.body())).containsExactly("Otto", "Pip");
        assertThat(second.body().at("/page/totalPages").asInt()).isEqualTo(2);

        Response heaviest = post("/pets/search?sort=weightKg,desc&size=3", "{}");
        assertThat(names(heaviest.body())).containsExactly("Bruno", "Rex", "Juno");
    }

    @Test
    void filtersInsideTheElementsOfAList() {
        // One vaccination that is rabies and has its booster due before 2026, not two that each do half.
        assertThat(names(post("/pets/search?sort=name", """
                {"filter": {"vaccinations": {"$some": {"vaccine": "rabies", "boosterDue": {"$lt": "2026-01-01"}}}}}""").body()))
                .containsExactly("Ada", "Bruno", "Mira", "Rex");
    }

    @Test
    void tellsAMicrochipThatIsNullFromOneNeverRecorded() {
        // §4.2: Otto and Rex have no microchip; Juno's was never recorded. The response shows what the filter saw.
        JsonNode unrecorded = post("/pets/search?sort=name", """
                {"filter": {"microchip": {"$exists": false}}}""").body();
        assertThat(names(unrecorded)).containsExactly("Juno");
        assertThat(unrecorded.at("/data/0").has("microchip")).isFalse();

        JsonNode none = post("/pets/search?sort=name", """
                {"filter": {"microchip": null}}""").body();
        assertThat(names(none)).containsExactly("Otto", "Rex");
        assertThat(none.at("/data/0/microchip").isNull()).isTrue();
    }

    @ParameterizedTest(name = "{0} is {1} at {2}")
    @CsvSource(delimiter = '|', textBlock = """
            {"filter": {"name": {"$eqq": "Ada"}}}                 | malformed-query      | /filter/name/$eqq
            {"filter": {"name": "Ada", "name": "Rex"}}            | malformed-query      | /filter/name
            {"filter": {}}                                        | malformed-query      | /filter
            {"filter": {"name": {"$regex": "^A"}}}                | unsupported-operator | /filter/name/$regex
            {"filter": {"internalNotes": {"$contains": "Pip"}}}   | unknown-field        | /filter/internalNotes
            {"filter": {"status": "Available"}}                   | invalid-operand      | /filter/status
            """)
    void aRejectionIsAProblemNamingTheConditionAndTheClause(String body, String condition, String pointer) {
        for (String path : List.of("/pets/search", "/pets/stats")) {
            Response rejected = post(path, body);
            assertThat(rejected.status()).as(path).isEqualTo(400);
            assertThat(rejected.contentType()).as(path).startsWith("application/problem+json");
            assertThat(rejected.body().get("type").asString()).as(path).isEqualTo("https://openpredicate.tech/problems/" + condition);
            assertThat(rejected.body().get("pointer").asString()).as(path).isEqualTo(pointer);
        }
    }

    @Test
    void aRejectionSaysWhatWouldHaveBeenAccepted() {
        assertThat(strings(post("/pets/search", """
                {"filter": {"status": "Available"}}""").body().get("accepted"))).containsExactly("available", "pending", "sold");
        assertThat(strings(post("/pets/search", """
                {"filter": {"colour": "red"}}""").body().get("queryableFields"))).contains("name", "status").doesNotContain("internalNotes");
    }

    @Test
    void sortsOnlyByWhatAFilterMayName() {
        Response rejected = post("/pets/search?sort=internalNotes", "{}");
        assertThat(rejected.status()).isEqualTo(400);
        assertThat(rejected.body().get("type").asString()).isEqualTo("https://openpredicate.tech/problems/unknown-field");
        assertThat(rejected.body().get("parameter").asString()).isEqualTo("sort");
        assertThat(strings(rejected.body().get("queryableFields"))).contains("name").doesNotContain("internalNotes");
    }

    @Test
    void neverReturnsWhatAFilterMayNotName() {
        Response all = post("/pets/search?size=50", "{}");
        assertThat(all.body().get("data")).hasSize(8);
        assertThat(all.text()).doesNotContain("internalNotes", "microchipRecorded");
    }

    @Test
    void publishesItsCapabilitiesAndFilterSchema() {
        JsonNode capabilities = get("/pets/capabilities").body();
        assertThat(capabilities.get("filterSchema").asString()).isEqualTo("/pets/filter-schema");
        assertThat(strings(capabilities.get("profiles"))).contains("core");

        JsonNode schema = get("/pets/filter-schema").body();
        assertThat(schema.at("/properties/$and/items/$ref").asString()).isEqualTo("#");
        assertThat(schema.at("/properties/status").isMissingNode()).isFalse();
        assertThat(schema.at("/properties/internalNotes").isMissingNode()).isTrue();
    }

    @Test
    void theApplicationsOwnEndpointTakesTheSameFilter() {
        JsonNode athens = post("/pets/stats", """
                {"filter": {"shelter.city": "Athens"}}""").body();
        assertThat(athens.get("count").asInt()).isEqualTo(3);
        assertThat(athens.get("bySpecies").toString()).isEqualTo("{\"cat\":1,\"dog\":2}");

        JsonNode everyone = post("/pets/stats", "{}").body();
        assertThat(everyone.get("count").asInt()).isEqualTo(8);
        assertThat(everyone.get("bySpecies").toString()).isEqualTo("{\"bird\":1,\"cat\":3,\"dog\":3,\"rabbit\":1}");
    }

    @Test
    void thePetSchemaIsTheSpecificationsExample() throws IOException {
        assertThat(StrictJson.parse(Files.readString(Path.of("src/main/resources/pet.schema.json"))))
                .as("src/main/resources/pet.schema.json has drifted from the specification's examples/pet.schema.json")
                .isEqualTo(StrictJson.parse(Files.readString(specRoot().resolve("examples/pet.schema.json"))));
    }

    // -- helpers ---------------------------------------------------------------------------------

    record Response(int status, String contentType, String link, String text) {
        JsonNode body() {
            return StrictJson.parse(text);
        }
    }

    Response post(String path, String body) {
        return send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build());
    }

    Response get(String path) {
        return send(HttpRequest.newBuilder(uri(path)).GET().build());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private static Response send(HttpRequest request) {
        try {
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.headers().firstValue("Content-Type").orElse(""),
                    response.headers().firstValue("Link").orElse(null), response.body());
        } catch (IOException error) {
            throw new IllegalStateException(error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(error);
        }
    }

    static List<String> names(JsonNode page) {
        List<String> out = new ArrayList<>();
        page.get("data").forEach(p -> out.add(p.get("name").asString()));
        return out;
    }

    static List<String> strings(JsonNode array) {
        assertThat(array).isNotNull();
        List<String> out = new ArrayList<>();
        array.forEach(v -> out.add(v.asString()));
        return out;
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

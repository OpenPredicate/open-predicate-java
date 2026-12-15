package tech.openpredicate.spring.boot;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tech.openpredicate.spring.boot.app.TestApplication;

/**
 * The starter in a running application: a resource declared in configuration with the
 * specification's generated pet.filter.json and pet.capabilities.json, its opt-in endpoint, and an
 * application controller using {@code @OpenPredicateFilter}, on PostgreSQL.
 */
@SpringBootTest(classes = TestApplication.class, properties = {
    "openpredicate.resources.pets.entity=tech.openpredicate.spring.boot.app.Pet",
    "openpredicate.resources.pets.fields=id,name,species,status,born,weightKg,neutered,microchip,tags,shelter.*,vaccinations.*",
    "openpredicate.resources.pets.endpoint.path=/pets/search",
    // pet.schema.json has none of these null, so a NULL is a member the record does not have (§4.2).
    "openpredicate.resources.pets.absent-when-null=species,born,weightKg,neutered,shelter,shelter.name,shelter.city,shelter.capacity,"
            + "vaccinations.boosterDue",
    "openpredicate.resources.pets.presence[microchip]=microchipRecorded",
    "spring.jpa.hibernate.ddl-auto=create-drop",
})
@AutoConfigureMockMvc
@Testcontainers
class SearchEndpointTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18");

    @DynamicPropertySource
    static void spec(DynamicPropertyRegistry registry) {
        Path examples = specRoot().resolve("examples");
        registry.add("openpredicate.resources.pets.filter-schema", () -> examples.resolve("pet.filter.json").toUri().toString());
        registry.add("openpredicate.resources.pets.capabilities", () -> examples.resolve("pet.capabilities.json").toUri().toString());
    }

    static Path specRoot() {
        String configured = System.getenv("OPENPREDICATE_SPEC");
        if (configured == null || configured.isBlank()) {
            configured = System.getProperty("openpredicate.spec", "../../open-predicate");
        }
        Path root = Path.of(configured).toAbsolutePath().normalize();
        if (!Files.exists(root.resolve("SPEC.md"))) {
            throw new IllegalStateException(root + " is not a checkout of OpenPredicate/open-predicate: set OPENPREDICATE_SPEC");
        }
        return root;
    }

    @Autowired
    MockMvc mvc;

    ResultActions search(String body) throws Exception {
        return search(body, "");
    }

    ResultActions search(String body, String query) throws Exception {
        return mvc.perform(post("/pets/search" + query).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void searches() throws Exception {
        search("{\"filter\": {\"status\": \"available\"}}", "?sort=name")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].name", contains("Ada", "Juno", "Otto", "Pip")))
                .andExpect(jsonPath("$.page.totalElements").value(4))
                .andExpect(header().string("Link", "</pets/capabilities>; rel=\"describedby\""));
    }

    @Test
    void combinesConditionsAndQuantifiesOverElements() throws Exception {
        search("{\"filter\": {\"$and\": [{\"status\": \"available\"}, {\"species\": {\"$in\": [\"cat\", \"dog\"]}}, {\"born\": {\"$gte\": \"2019-01-01\"}}]}}", "?sort=name")
                .andExpect(jsonPath("$.data[*].name", contains("Ada", "Juno")));
        // §5.9: one vaccination has to be rabies with a booster due before 2025.
        search("{\"filter\": {\"vaccinations\": {\"$some\": {\"vaccine\": \"rabies\", \"boosterDue\": {\"$lt\": \"2025-01-01\"}}}}}", "?sort=name")
                .andExpect(jsonPath("$.data[*].name", contains("Bruno", "Rex")));
        search("{\"filter\": {\"tags\": {\"$some\": {\"$eq\": \"senior\"}}, \"shelter.city\": \"Athens\"}}", "?sort=name")
                .andExpect(jsonPath("$.data[*].name", contains("Ada", "Bruno")));
    }

    @Test
    void anEmptyFilterIsMalformedButNoFilterIsNoRestriction() throws Exception {
        rejected("{\"filter\": {}}", "malformed-query", "/filter");
        search("{}").andExpect(status().isOk()).andExpect(jsonPath("$.page.totalElements").value(8));
        search("{\"filter\": null}").andExpect(status().isOk()).andExpect(jsonPath("$.page.totalElements").value(8));
    }

    @Test
    void anEmptyBodyMatchesEverythingAndPagesCompose() throws Exception {
        search("", "?size=3&page=1&sort=name,desc")
                .andExpect(jsonPath("$.data[*].name", contains("Nadia", "Mira", "Juno")))
                .andExpect(jsonPath("$.page.totalElements").value(8))
                .andExpect(jsonPath("$.page.totalPages").value(3));
    }

    @Test
    void returnsOnlyWhatAClientMayFilterOn() throws Exception {
        search("{\"filter\": {\"name\": \"Ada\"}}")
                .andExpect(jsonPath("$.data[0].shelter.city").value("Athens"))
                .andExpect(jsonPath("$.data[0].internalNotes").doesNotExist());
    }

    void rejected(String body, String condition, String pointer) throws Exception {
        search(body)
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("Link", "</pets/capabilities>; rel=\"describedby\""))
                .andExpect(jsonPath("$.type").value("https://openpredicate.tech/problems/" + condition))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.pointer").value(pointer));
    }

    @Test
    void rejectsWithTheConditionAndThePointer() throws Exception {
        rejected("{\"filter\": {\"name\": {\"$eqq\": \"Ada\"}}}", "malformed-query", "/filter/name/$eqq");
        rejected("{\"filter\": {\"name\": {\"$eq\": \"Ada\", \"$eq\": \"Rex\"}}}", "malformed-query", "/filter/name/$eq");
        rejected("{\"filter\": {\"internalNotes\": {\"$contains\": \"Pip\"}}}", "unknown-field", "/filter/internalNotes");
        rejected("{\"filter\": {\"name\": {\"$regex\": \"^A\"}}}", "unsupported-operator", "/filter/name/$regex");
        rejected("{\"filter\": {\"status\": \"Available\"}}", "invalid-operand", "/filter/status");
        rejected("[1]", "malformed-query", "");
    }

    @Test
    void saysWhatWouldHaveBeenAccepted() throws Exception {
        search("{\"filter\": {\"status\": \"Available\"}}").andExpect(jsonPath("$.accepted", contains("available", "pending", "sold")));
        search("{\"filter\": {\"colour\": \"red\"}}").andExpect(jsonPath("$.queryableFields", hasItem("status")));
        // §8: an unsupported-operator lists what is accepted where it was written.
        search("{\"filter\": {\"name\": {\"$regex\": \"^A\"}}}")
                .andExpect(jsonPath("$.acceptedOperators", hasItem("$like")))
                .andExpect(jsonPath("$.acceptedOperators", not(hasItem("$regex"))));
        // Inside a quantifier, what the elements hold.
        search("{\"filter\": {\"vaccinations\": {\"$some\": {\"brand\": \"x\"}}}}")
                .andExpect(jsonPath("$.queryableFields", contains("vaccine", "administeredAt", "boosterDue")));
    }

    @Test
    void existsIsAnsweredFromHowEachColumnStoresAbsence() throws Exception {
        // Rex and Otto have no microchip (null); Juno's is not recorded (absent). A flag keeps them apart (§4.2).
        search("{\"filter\": {\"microchip\": {\"$exists\": false}}}", "?sort=name")
                .andExpect(jsonPath("$.data[*].name", contains("Juno")))
                .andExpect(jsonPath("$.data[0].microchip").doesNotExist())
                .andExpect(jsonPath("$.data[0].microchipRecorded").doesNotExist());
        search("{\"filter\": {\"microchip\": null}}", "?sort=name")
                .andExpect(jsonPath("$.data[*].name", contains("Otto", "Rex")))
                .andExpect(jsonPath("$.data[0].microchip").value(nullValue()));
        // A booster that is NULL is one the vaccination does not have.
        search("{\"filter\": {\"vaccinations\": {\"$some\": {\"boosterDue\": {\"$exists\": false}}}}}")
                .andExpect(jsonPath("$.data[*].name", contains("Rex")))
                .andExpect(jsonPath("$.data[0].vaccinations", hasSize(2)))
                .andExpect(jsonPath("$.data[0].vaccinations[*].boosterDue", hasSize(1)));
        // The schema, generated from a boosterDue that is never null, does not offer $isNull on it.
        rejected("{\"filter\": {\"vaccinations\": {\"$some\": {\"boosterDue\": {\"$isNull\": true}}}}}", "unsupported-operator",
                "/filter/vaccinations/$some/boosterDue/$isNull");
    }

    @Test
    void sortsOnlyByQueryableFields() throws Exception {
        // The sort parameter is not in the body, so the problem names it rather than pointing into the body.
        search("{\"filter\": {\"status\": \"sold\"}}", "?sort=internalNotes")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("https://openpredicate.tech/problems/unknown-field"))
                .andExpect(jsonPath("$.parameter").value("sort"))
                .andExpect(jsonPath("$.pointer").doesNotExist())
                .andExpect(jsonPath("$.queryableFields", hasItem("name")))
                .andExpect(jsonPath("$.queryableFields", not(hasItem("internalNotes"))));
        // A queryable field that is not a plain attribute is not sortable either, and is not listed as one.
        search("{\"filter\": {\"status\": \"sold\"}}", "?sort=tags")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.queryableFields", not(hasItem("tags"))))
                .andExpect(jsonPath("$.queryableFields", not(hasItem("shelter.*"))));
    }

    @Test
    void publishesItsCapabilitiesAndFilterSchemaBesideTheCollection() throws Exception {
        // SPEC.md §2.2: GET {collection}/capabilities, the collection being /pets for /pets/search.
        String etag = mvc.perform(get("/pets/capabilities"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().exists("ETag"))
                .andExpect(jsonPath("$.filterSchema").value("/pets/filter-schema"))
                .andExpect(jsonPath("$.profiles", hasItem("core")))
                .andReturn().getResponse().getHeader("ETag");
        mvc.perform(get("/pets/capabilities").header("If-None-Match", etag))
                .andExpect(status().isNotModified())
                .andExpect(header().string("ETag", etag));
        mvc.perform(get("/pets/capabilities").header("If-None-Match", "\"stale\""))
                .andExpect(status().isOk());
        mvc.perform(get("/pets/filter-schema"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.$id").value("https://api.example.com/schemas/pet.filter.json"));
        // Where 0.1.0 served them.
        mvc.perform(get("/pets/search/capabilities")).andExpect(status().isOk()).andExpect(header().string("ETag", etag));
        mvc.perform(get("/pets/search/filter-schema")).andExpect(status().isOk());
    }

    @Test
    void theCollectionIsTheEndpointWithoutSearch() {
        org.assertj.core.api.Assertions.assertThat(tech.openpredicate.spring.boot.web.SearchEndpoint.collectionOf("/pets/search")).isEqualTo("/pets");
        org.assertj.core.api.Assertions.assertThat(tech.openpredicate.spring.boot.web.SearchEndpoint.collectionOf("/pets/search/")).isEqualTo("/pets");
        org.assertj.core.api.Assertions.assertThat(tech.openpredicate.spring.boot.web.SearchEndpoint.collectionOf("/v1/pets")).isEqualTo("/v1/pets");
        org.assertj.core.api.Assertions.assertThat(tech.openpredicate.spring.boot.web.SearchEndpoint.collectionOf("/search")).isEqualTo("");
    }

    @Test
    void theArgumentResolverServesTheApplicationsOwnEndpoint() throws Exception {
        mvc.perform(post("/custom/pet-names").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"filter\": {\"tags\": {\"$some\": {\"$in\": [\"rescue\"]}}}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", containsInAnyOrder("Bruno", "Rex")));
        mvc.perform(post("/custom/pet-names").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"filter\": {\"secret\": 1}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("https://openpredicate.tech/problems/unknown-field"))
                .andExpect(jsonPath("$.pointer").value("/filter/secret"))
                .andExpect(jsonPath("$.queryableFields", not(hasItem("internalNotes"))));
    }
}

package tech.openpredicate.examples.mcp;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.ai.mcp.customizer.McpServerCustomizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.Resource;
import tech.openpredicate.StrictJson;
import tech.openpredicate.schema.FilterSchemaOptions;
import tech.openpredicate.spring.boot.SearchResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * An MCP server whose {@code search_pets} tool takes an OpenPredicate filter: the Spring AI
 * counterpart of the specification's {@code examples/mcp-server} and of open-predicate-python's
 * {@code examples/fastmcp}.
 */
@SpringBootApplication
public class PetSearchApplication {

    public static void main(String[] args) {
        SpringApplication.run(PetSearchApplication.class, args);
    }

    /**
     * The pets search resource. Its filter schema is generated at startup from pet.schema.json,
     * with the options of the specification's examples/pet.open-predicate.config.json, so it is
     * the specification's examples/pet.filter.json. {@code internalNotes} is not in the
     * allowlist: the schema marks it {@code x-open-predicate: false}.
     */
    @Bean
    SearchResource<Pet> pets(@Value("classpath:pet.schema.json") Resource petSchema) {
        return SearchResource.builder("pets", Pet.class)
                .binding(b -> b.fields("id", "name", "species", "status", "born", "weightKg", "neutered",
                                "microchip", "tags", "shelter.*", "vaccinations.*")
                        // §4.2: a pet with a null microchip has none; one without the member has none recorded.
                        .presence("microchip", "microchipRecorded")
                        // pet.schema.json has none of these null, so a NULL is a member the record does not
                        // have. A column that says neither declines $exists, which it could only guess at.
                        .absentWhenNull("species", "born", "weightKg", "neutered", "shelter", "shelter.name", "shelter.city",
                                "shelter.capacity", "vaccinations.boosterDue"))
                .resourceSchema(read(petSchema), FilterSchemaOptions.builder()
                        .id("https://api.example.com/schemas/pet.filter.json")
                        .build())
                .build();
    }

    /**
     * The one tool, registered with its explicit input schema rather than one derived from a
     * method. Spring AI collects beans of type {@code List<SyncToolSpecification>}; a bare
     * {@code SyncToolSpecification} bean is silently left out of {@code tools/list}.
     */
    @Bean
    List<SyncToolSpecification> searchPets(SearchPetsTool tool) {
        return List.of(SyncToolSpecification.builder().tool(tool.definition()).callHandler(tool::call).build());
    }

    /**
     * The MCP SDK validates a tool's arguments against its input schema before the handler runs,
     * and answers a failure with its own message. That would answer every rejected filter with
     * a JSON Schema error dump instead of the §8 problem, so the tool validates instead.
     */
    @Bean
    McpServerCustomizer<McpServer.SyncSpecification<?>> theToolValidatesItsArguments() {
        return server -> server.validateToolInputs(false);
    }

    /**
     * Spring AI reads MCP requests with its {@code mcpServerJsonMapper}, whose default inclusion
     * is NON_NULL for values and for contents alike, so a null inside a map is dropped when the
     * request's params become the tool's arguments: {@code {"microchip": null, "species": "dog"}}
     * reaches the tool as {@code {"species": "dog"}}, a broader filter, with no error. This keeps
     * that mapper as it is, except that a map keeps its nulls. (Declaring a {@code JsonMapper}
     * bean instead would make Spring Boot leave out its own.)
     */
    @Bean
    static BeanPostProcessor keepNullsInToolArguments() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String name) {
                if (name.equals("mcpServerJsonMapper") && bean instanceof JsonMapper mapper) {
                    return mapper.rebuild()
                            .changeDefaultPropertyInclusion(inclusion -> inclusion.withContentInclusion(JsonInclude.Include.ALWAYS))
                            .build();
                }
                return bean;
            }
        };
    }

    /** The eight pets of the specification's examples/mcp-server/pets.mjs. */
    @Bean
    ApplicationRunner seed(PetRepository pets) {
        return args -> {
            if (pets.count() > 0) {
                return;
            }
            JsonNode records;
            try (InputStream in = PetSearchApplication.class.getResourceAsStream("/pets.json")) {
                records = StrictJson.parse(in.readAllBytes());
            }
            for (JsonNode r : records) {
                Pet pet = new Pet();
                pet.setId(r.get("id").asString());
                pet.setName(r.get("name").asString());
                pet.setSpecies(r.get("species").asString());
                pet.setStatus(r.get("status").asString());
                pet.setBorn(LocalDate.parse(r.get("born").asString()));
                pet.setWeightKg(r.get("weightKg").asDouble());
                pet.setNeutered(r.get("neutered").asBoolean());
                pet.setMicrochip(r.hasNonNull("microchip") ? r.get("microchip").asString() : null);
                pet.setMicrochipRecorded(r.has("microchip"));
                List<String> tags = new ArrayList<>();
                r.get("tags").forEach(t -> tags.add(t.asString()));
                pet.setTags(tags);
                JsonNode s = r.get("shelter");
                Shelter shelter = new Shelter();
                shelter.setName(s.get("name").asString());
                shelter.setCity(s.get("city").asString());
                shelter.setCapacity(s.get("capacity").asInt());
                pet.setShelter(shelter);
                List<Vaccination> vaccinations = new ArrayList<>();
                for (JsonNode v : r.get("vaccinations")) {
                    Vaccination vaccination = new Vaccination();
                    vaccination.setVaccine(v.get("vaccine").asString());
                    if (v.hasNonNull("administeredAt")) {
                        vaccination.setAdministeredAt(OffsetDateTime.parse(v.get("administeredAt").asString()));
                    }
                    if (v.hasNonNull("boosterDue")) {
                        vaccination.setBoosterDue(LocalDate.parse(v.get("boosterDue").asString()));
                    }
                    vaccinations.add(vaccination);
                }
                pet.setVaccinations(vaccinations);
                pet.setInternalNotes(r.path("internalNotes").asString(null));
                pets.save(pet);
            }
        };
    }

    private static JsonNode read(Resource resource) {
        try (InputStream in = resource.getInputStream()) {
            return StrictJson.parse(in.readAllBytes());
        } catch (IOException error) {
            throw new UncheckedIOException("cannot read " + resource, error);
        }
    }
}

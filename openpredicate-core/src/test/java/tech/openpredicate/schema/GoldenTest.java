package tech.openpredicate.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import org.junit.jupiter.api.Test;
import tech.openpredicate.Spec;
import tools.jackson.databind.JsonNode;

/**
 * The committed example is what {@code npm run generate:example} writes:
 * {@code node tools/generate-filter-schema.mjs --config examples/pet.open-predicate.config.json}.
 * The port, given the same config, writes the same bytes.
 */
class GoldenTest {

    private static FilterSchemaGenerator.Result fromConfig() {
        FilterSchemaOptions options = FilterSchemaOptions.fromJson(
                Spec.json("examples", "pet.open-predicate.config.json"), Spec.path("examples"));
        return FilterSchemaGenerator.generateFilterSchema(Spec.json("examples", "pet.schema.json"), options);
    }

    private static String committed(String name) throws IOException {
        return Files.readString(Spec.path("examples", name), StandardCharsets.UTF_8);
    }

    @Test
    void theFilterSchemaIsByteIdenticalToTheCommittedExample() throws IOException {
        assertEquals(committed("pet.filter.json"), FilterSchemaGenerator.toJson(fromConfig().schema()));
    }

    @Test
    void theCapabilityDocumentIsByteIdenticalToTheCommittedExample() throws IOException {
        assertEquals(committed("pet.capabilities.json"), FilterSchemaGenerator.toJson(fromConfig().capabilities()));
    }

    @Test
    void theTreesAreEqualToo() {
        FilterSchemaGenerator.Result result = fromConfig();
        JsonNode schema = Spec.json("examples", "pet.filter.json");
        JsonNode capabilities = Spec.json("examples", "pet.capabilities.json");
        assertEquals(schema, result.schema());
        assertEquals(capabilities, result.capabilities());
        assertEquals(List.of(), result.warnings());
    }
}

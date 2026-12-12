package tech.openpredicate.schema;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import java.util.List;
import tech.openpredicate.Grammar;
import tech.openpredicate.StrictJson;
import tools.jackson.databind.JsonNode;

/** JSON Schema validation for the tests, configured as {@link tech.openpredicate.FilterValidator} is. */
final class Schemas {

    static final Schema GRAMMAR = compile(Grammar.schema());

    private Schemas() {}

    /** A fresh registry each time, since generated schemas share an {@code $id} across options. */
    static Schema compile(JsonNode schema) {
        return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
                b -> b.schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()))
                .getSchema(schema);
    }

    /** Errors of {@code schema} against the 2020-12 meta-schema. */
    static List<Error> metaErrors(JsonNode schema) {
        return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                .getSchema(SchemaLocation.of("https://json-schema.org/draft/2020-12/schema"))
                .validate(schema);
    }

    static JsonNode json(String text) {
        return StrictJson.parse(text);
    }
}

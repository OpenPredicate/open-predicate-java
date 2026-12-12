package tech.openpredicate;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tech.openpredicate.schema.FilterSchemaGenerator;
import tech.openpredicate.schema.FilterSchemaOptions;

/**
 * A {@link FilterValidator} over the schema this library generates for the pet example behaves
 * exactly as one over the committed {@code examples/pet.filter.json}: same verdict, same §8
 * condition, same pointer, same detail, for FilterValidatorTest's cases and the generator's own.
 */
class GeneratedSchemaValidatorTest {

    private static final FilterValidator COMMITTED = FilterValidator.builder()
            .filterSchema(Spec.json("examples", "pet.filter.json"))
            .capabilities(Spec.json("examples", "pet.capabilities.json"))
            .build();
    private static final FilterValidator GENERATED = generated();

    private static FilterValidator generated() {
        FilterSchemaGenerator.Result result = FilterSchemaGenerator.generateFilterSchema(Spec.json("examples", "pet.schema.json"),
                FilterSchemaOptions.fromJson(Spec.json("examples", "pet.open-predicate.config.json"), Spec.path("examples")));
        return FilterValidator.builder().filterSchema(result.schema()).capabilities(result.capabilities()).build();
    }

    static Stream<Arguments> filters() {
        Stream<Arguments> validatorCases = FilterValidatorTest.rejected().map(a -> Arguments.of(a.get()[0], a.get()[1]));
        Stream<Arguments> more = Stream.of(
                "{\"status\": \"available\", \"species\": {\"$in\": [\"cat\", \"dog\"]}}",
                "{\"tags\": {\"$some\": {\"$in\": [\"rescue\", \"senior\"]}}}",
                "{\"name\": {\"$like\": \"50\\\\%%\"}}",
                "{\"$or\": [{\"microchip\": {\"$ne\": \"X\"}}, {\"microchip\": {\"$isNull\": true}}]}",
                "{\"vaccinations\": {\"$some\": {\"vaccine\": \"rabies\", \"administeredAt\": {\"$gt\": \"2024-01-01T00:00:00Z\"}}}}",
                "{\"shelter.city\": {\"$ilike\": \"%amsterdam%\"}}",
                "{\"colour\": \"red\"}",
                "{\"status\": \"Available\"}",
                "{\"tags\": {\"$in\": [\"urgent\"]}}",
                "{\"born\": {\"$gte\": 2020}}",
                "{\"weightKg\": 500}",
                "{\"name\": {\"$eq\": \"Fido\", \"$unknownAs\": true}}",
                "{\"microchip\": {\"$unknownAs\": true}}",
                "{\"vaccinations\": {\"$some\": {\"brand\": \"x\"}}}",
                "{\"status\": {\"$exists\": true}}")
                .map(f -> Arguments.of(f, f));
        return Stream.concat(validatorCases, more);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("filters")
    void theGeneratedSchemaValidatesAsTheCommittedOneDoes(String title, String filter) {
        Optional<Problem> expected = COMMITTED.validate(StrictJson.parse(filter));
        Optional<Problem> actual = GENERATED.validate(StrictJson.parse(filter));
        assertEquals(expected.map(Problem::toMap), actual.map(Problem::toMap));
    }
}

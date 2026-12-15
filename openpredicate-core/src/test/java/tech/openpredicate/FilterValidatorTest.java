package tech.openpredicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;

/** The validator agrees with the specification's fixtures, and maps each rejection to its §8 condition. */
class FilterValidatorTest {

    private static final FilterValidator GRAMMAR_ONLY = FilterValidator.grammarOnly();
    private static final FilterValidator PETS = FilterValidator.builder()
            .filterSchema(Spec.json("examples", "pet.filter.json"))
            .capabilities(Spec.json("examples", "pet.capabilities.json"))
            .build();

    static Stream<Path> fixtures(String kind) throws IOException {
        return Files.list(Spec.path("tests", "fixtures", kind)).filter(p -> p.toString().endsWith(".json")).sorted();
    }

    static Stream<Path> valid() throws IOException {
        return fixtures("valid");
    }

    static Stream<Path> invalid() throws IOException {
        return fixtures("invalid");
    }

    private static JsonNode read(Path path) throws IOException {
        return StrictJson.parse(Files.readAllBytes(path));
    }

    @ParameterizedTest
    @MethodSource("valid")
    void everyValidFixturePassesTheGrammar(Path fixture) throws IOException {
        JsonNode node = read(fixture);
        Optional<Problem> problem = GRAMMAR_ONLY.validate(node.has("query") ? node.get("query") : node);
        assertTrue(problem.isEmpty(), () -> problem.get().getMessage());
    }

    @ParameterizedTest
    @MethodSource("invalid")
    void everyInvalidFixtureIsMalformed(Path fixture) throws IOException {
        Optional<Problem> problem = GRAMMAR_ONLY.validate(read(fixture).get("query"));
        assertTrue(problem.isPresent(), "accepted");
        assertEquals(Condition.MALFORMED_QUERY, problem.get().condition());
    }

    static Stream<Arguments> rejected() {
        String nested = "{\"neutered\": true}";
        for (int i = 0; i < 10; i++) {
            nested = "{\"$not\": " + nested + "}";
        }
        String set = IntStream.range(0, 1001).mapToObj(n -> "\"" + n + "\"").reduce((a, b) -> a + "," + b).orElseThrow();
        return Stream.of(
                Arguments.of("a misspelled operator", "{\"name\": {\"$eqq\": \"Ada\"}}", Condition.MALFORMED_QUERY, "/filter/name/$eqq"),
                Arguments.of("a field that is not queryable", "{\"internalNotes\": \"x\"}", Condition.UNKNOWN_FIELD, "/filter/internalNotes"),
                Arguments.of("a $$-escaped field that is not queryable", "{\"$$secret\": 1}", Condition.UNKNOWN_FIELD, "/filter/$$secret"),
                Arguments.of("an operator outside the profiles", "{\"name\": {\"$regex\": \"^A\"}}", Condition.UNSUPPORTED_OPERATOR, "/filter/name/$regex"),
                Arguments.of("a value outside a closed domain", "{\"status\": \"Available\"}", Condition.INVALID_OPERAND, "/filter/status"),
                Arguments.of("a date that is not a date", "{\"born\": {\"$gte\": \"yesterday\"}}", Condition.INVALID_OPERAND, "/filter/born/$gte"),
                Arguments.of("a malformed $like escape", "{\"name\": {\"$like\": \"a\\\\b\"}}", Condition.INVALID_OPERAND, "/filter/name/$like"),
                Arguments.of("a trailing $like backslash", "{\"name\": {\"$ilike\": \"a\\\\\\\\\\\\\"}}", Condition.INVALID_OPERAND, "/filter/name/$ilike"),
                Arguments.of("nesting past maxDepth", nested, Condition.QUERY_TOO_COMPLEX, "/filter"),
                Arguments.of("a set past maxSetLength", "{\"name\": {\"$in\": [" + set + "]}}", Condition.QUERY_TOO_COMPLEX, "/filter/name/$in"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejected")
    void rejectionsNameTheirConditionAndClause(String title, String filter, Condition condition, String pointer) {
        Problem problem = PETS.validate(StrictJson.parse(filter)).orElseThrow(() -> new AssertionError("accepted"));
        assertEquals(condition, problem.condition(), problem.detail());
        assertEquals(pointer, problem.pointer());
        assertEquals("https://openpredicate.tech/problems/" + condition.slug(), problem.toMap().get("type"));
    }

    @Test
    void wellFormedFiltersPass() {
        for (String filter : List.of(
                "{\"status\": \"available\", \"species\": {\"$in\": [\"cat\", \"dog\"]}}",
                "{\"tags\": {\"$some\": {\"$in\": [\"rescue\", \"senior\"]}}}",
                "{\"name\": {\"$like\": \"50\\\\%%\"}}",
                "{\"name\": {\"$like\": \"back\\\\\\\\slash\"}}",
                "{\"$or\": [{\"microchip\": {\"$ne\": \"X\"}}, {\"microchip\": {\"$isNull\": true}}]}")) {
            Optional<Problem> problem = PETS.validate(StrictJson.parse(filter));
            assertTrue(problem.isEmpty(), () -> filter + ": " + problem.get().getMessage());
        }
    }

    @Test
    void aRejectionSaysWhatWouldHaveBeenAccepted() {
        List<?> fields = (List<?>) PETS.validate(StrictJson.parse("{\"colour\": \"red\"}")).orElseThrow().extra().get("queryableFields");
        assertTrue(fields.contains("status"));
        assertEquals(List.of("available", "pending", "sold"),
                PETS.validate(StrictJson.parse("{\"status\": \"Available\"}")).orElseThrow().extra().get("accepted"));
        assertThrows(Problem.class, () -> PETS.check(StrictJson.parse("{\"colour\": \"red\"}")));
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new java.util.ArrayList<>();
        array.forEach(n -> out.add(n.asString()));
        return out;
    }

    /** §8: an unsupported-operator names what is accepted where the clause was written. */
    @Test
    void aDeclinedOperatorSaysWhatIsAcceptedThere() {
        JsonNode capabilities = Spec.json("examples", "pet.capabilities.json");
        Problem p = PETS.validate(StrictJson.parse("{\"name\": {\"$regex\": \"^A\"}}")).orElseThrow();
        assertEquals(strings(capabilities.get("fields").get("name").get("operators")), p.extra().get("acceptedOperators"));
        assertEquals("$regex is not available on this field. This endpoint offers core, strings, ranges, collections.", p.detail());
        // Inside a quantifier: the operators on the member of the element.
        p = PETS.validate(StrictJson.parse("{\"vaccinations\": {\"$some\": {\"vaccine\": {\"$like\": \"r%\"}}}}")).orElseThrow();
        assertEquals(Condition.UNSUPPORTED_OPERATOR, p.condition());
        assertEquals("/filter/vaccinations/$some/vaccine/$like", p.pointer());
        assertEquals(List.of("$eq", "$ne", "$in", "$nin", "$not"), p.extra().get("acceptedOperators"));
        // An array of scalars: the operators on an element.
        p = PETS.validate(StrictJson.parse("{\"tags\": {\"$some\": {\"$gt\": \"a\"}}}")).orElseThrow();
        assertEquals("/filter/tags/$some/$gt", p.pointer());
        assertTrue(((List<?>) p.extra().get("acceptedOperators")).contains("$like"));
        assertTrue(!((List<?>) p.extra().get("acceptedOperators")).contains("$gt"));
    }

    /** §8: a declined logical operator is answered with the logical operators accepted. */
    @Test
    void aDeclinedLogicalOperatorSaysWhichAreAccepted() {
        tech.openpredicate.schema.FilterSchemaGenerator.Result noOr = tech.openpredicate.schema.FilterSchemaGenerator.generateFilterSchema(
                Spec.json("examples", "pet.schema.json"), tech.openpredicate.schema.FilterSchemaOptions.builder().dropOperators("$or").build());
        FilterValidator validator = FilterValidator.builder().filterSchema(noOr.schema()).capabilities(noOr.capabilities()).build();
        Problem p = validator.validate(StrictJson.parse("{\"$and\": [{\"$or\": [{\"name\": \"Ada\"}]}]}")).orElseThrow();
        assertEquals(Condition.UNSUPPORTED_OPERATOR, p.condition());
        assertEquals("/filter/$and/0/$or", p.pointer());
        assertTrue(p.detail().startsWith("$or is not accepted in a filter here."), p.detail());
        assertEquals(strings(noOr.capabilities().get("logicalOperators")), p.extra().get("acceptedOperators"));
        assertEquals(List.of("$and", "$nor", "$not"), p.extra().get("acceptedOperators"));
    }

    /** §8: an unknown path inside a quantifier is answered with the members its elements hold, as written there. */
    @Test
    void anUnknownMemberOfAnElementIsAnsweredWithTheElementsMembers() {
        Problem p = PETS.validate(StrictJson.parse("{\"vaccinations\": {\"$some\": {\"brand\": \"x\"}}}")).orElseThrow();
        assertEquals(Condition.UNKNOWN_FIELD, p.condition());
        assertEquals("/filter/vaccinations/$some/brand", p.pointer());
        assertEquals(List.of("vaccine", "administeredAt", "boosterDue"), p.extra().get("queryableFields"));
        p = PETS.validate(StrictJson.parse("{\"$or\": [{\"vaccinations\": {\"$every\": {\"$not\": {\"vaccine.name\": \"x\"}}}}]}")).orElseThrow();
        assertEquals("/filter/$or/0/vaccinations/$every/$not/vaccine.name", p.pointer());
        assertEquals(List.of("vaccine", "administeredAt", "boosterDue"), p.extra().get("queryableFields"));
        // At the top level, still the record's fields.
        assertTrue(((List<?>) PETS.validate(StrictJson.parse("{\"vaccine\": \"rabies\"}")).orElseThrow().extra().get("queryableFields"))
                .contains("vaccinations"));
    }

    /** §7: the clauses and nesting inside $some and $every count like any other. */
    @Test
    void quantifiedClausesCountTowardTheLimits() {
        String nine = "{\"vaccine\": \"rabies\"}";
        for (int i = 0; i < 8; i++) {
            nine = "{\"$not\": " + nine + "}";
        }
        String deep = "{\"$not\": " + nine + "}";
        // The record's level, the quantifier's, and nine or ten levels inside it.
        assertTrue(PETS.validate(StrictJson.parse("{\"vaccinations\": {\"$some\": " + nine + "}}")).isEmpty(), "ten deep is within the limit");
        Problem p = PETS.validate(StrictJson.parse("{\"vaccinations\": {\"$some\": " + deep + "}}")).orElseThrow();
        assertEquals(Condition.QUERY_TOO_COMPLEX, p.condition(), p.detail());
        assertEquals("/filter", p.pointer());
        // Through a field-level $not too.
        assertEquals(Condition.QUERY_TOO_COMPLEX, PETS.validate(StrictJson.parse(
                "{\"vaccinations\": {\"$not\": {\"$every\": " + deep + "}}}")).orElseThrow().condition());

        String many = IntStream.range(0, 100).mapToObj(n -> "{\"vaccine\": \"rabies\"}").reduce((a, b) -> a + "," + b).orElseThrow();
        p = PETS.validate(StrictJson.parse("{\"vaccinations\": {\"$some\": {\"$or\": [" + many + "]}}}")).orElseThrow();
        assertEquals(Condition.QUERY_TOO_COMPLEX, p.condition());
        assertTrue(p.detail().contains("102 clauses"), p.detail());
        // Over an array of scalars, the element's constraint is a clause.
        String tags = IntStream.range(0, 50).mapToObj(n -> "{\"tags\": {\"$some\": {\"$eq\": \"t" + n + "\"}}}")
                .reduce((a, b) -> a + "," + b).orElseThrow();
        p = PETS.validate(StrictJson.parse("{\"$and\": [" + tags + "]}")).orElseThrow();
        assertEquals(Condition.QUERY_TOO_COMPLEX, p.condition());
        assertTrue(p.detail().contains("101 clauses"), p.detail());
    }

    @Test
    void escapes() {
        assertTrue(FilterValidator.wellEscaped("a\\%b\\_c\\\\"));
        assertTrue(!FilterValidator.wellEscaped("a\\b"));
        assertTrue(!FilterValidator.wellEscaped("a\\"));
    }
}

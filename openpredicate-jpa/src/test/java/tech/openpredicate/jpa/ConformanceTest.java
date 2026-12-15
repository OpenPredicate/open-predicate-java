package tech.openpredicate.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tech.openpredicate.Condition;
import tech.openpredicate.Problem;
import tools.jackson.databind.JsonNode;

/**
 * The specification's conformance vectors for every implemented profile, through three bindings
 * of the same ten records: all of it in a {@code jsonb} document; a document with four paths
 * promoted to typed columns; and typed attributes only, with no document. The document and typed
 * bindings run them again listing only the arrays, not their elements' members, which exposing
 * an array exposes (§3.5).
 */
class ConformanceTest {

    static final List<String> SUITES = List.copyOf(OpenPredicateSpecifications.IMPLEMENTED_PROFILES);
    static final JsonNode RECORDS = Spec.json("conformance", "core.json").get("records");
    static final Set<String> FIELDS = Records.keyPaths(RECORDS);

    static final JpaBinding<DocRecord> DOCUMENT = JpaBinding.builder(DocRecord.class)
            .fields(FIELDS.toArray(String[]::new)).document("doc").build();
    static final JpaBinding<HybridRecord> HYBRID = JpaBinding.builder(HybridRecord.class)
            .fields(FIELDS.toArray(String[]::new)).document("doc").build();
    static final JpaBinding<TypedRecord> TYPED = typed(FIELDS);

    /** Each array, and none of its elements' members. */
    static final Set<String> ARRAYS_ONLY = Records.keyPaths(RECORDS, false);
    static final JpaBinding<DocRecord> DOCUMENT_ARRAYS_ONLY = JpaBinding.builder(DocRecord.class)
            .fields(ARRAYS_ONLY.toArray(String[]::new)).document("doc").build();
    static final JpaBinding<TypedRecord> TYPED_ARRAYS_ONLY = typed(ARRAYS_ONLY);

    static JpaBinding<TypedRecord> typed(Set<String> fields) {
        return JpaBinding.builder(TypedRecord.class)
                .fields(fields.stream().filter(f -> !f.equals("notes") && !f.startsWith("notes.")).toArray(String[]::new))
                .field("$$rate", "rate")
                .field("size\\.raw", "sizeRaw")
                .absentWhenNull("species", "born", "shelter.capacity", "vaccinations.boosterDue", "$$rate", "size\\.raw")
                .presence("microchip", "microchipPresent")
                .build();
    }

    /**
     * The vectors the typed binding rejects, and the problem it rejects each with. A typed
     * binding either gives the vector's answer or refuses the filter; it never answers wrongly.
     */
    record Rejected(Condition condition, String pointer, String why) {}

    static final String NOTES = "notes is a string, a number, an array, an object, a boolean and null across the records: "
            + "no typed attribute holds it, so the typed binding does not expose it";
    static final String STRUCTURAL = "structural equality (§5.1) of an embeddable or a collection with an object or array operand "
            + "is not implemented for typed attributes";

    static final Map<String, Rejected> TYPED_REJECTS = Map.ofEntries(
            Map.entry("c03", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("d05", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("d06", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("d07", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("d08", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("d09", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("q08", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("q10", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("s01", new Rejected(Condition.UNSUPPORTED_OPERATOR, "/filter/shelter/$eq", STRUCTURAL)),
            Map.entry("s02", new Rejected(Condition.UNSUPPORTED_OPERATOR, "/filter/tags/$eq", STRUCTURAL)),
            Map.entry("s03", new Rejected(Condition.UNSUPPORTED_OPERATOR, "/filter/tags/$in/0", STRUCTURAL)),
            Map.entry("s04", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("s05", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("f09", new Rejected(Condition.INVALID_OPERAND, "/filter/vaccinations/$in/0",
                    "an array attribute can never hold the string \"rabies\"; the operand is rejected at the boundary (§4.3)")),
            Map.entry("n05", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)));

    @BeforeAll
    static void load() {
        for (String suite : SUITES) {
            assertEquals(RECORDS, Spec.json("conformance", suite + ".json").get("records"), suite + " has the same records");
        }
        Records.load("pets", RECORDS, true, true);
    }

    static Stream<Arguments> vectors() {
        List<Arguments> out = new ArrayList<>();
        for (String suite : SUITES) {
            for (JsonNode vector : Spec.json("conformance", suite + ".json").get("vectors")) {
                out.add(Arguments.of(suite + " " + vector.get("id").asString() + ": " + vector.get("title").asString(), vector));
            }
        }
        return out.stream();
    }

    static List<String> expected(JsonNode vector) {
        List<String> ids = new ArrayList<>();
        vector.get("expect").forEach(id -> ids.add(id.asString()));
        ids.sort(null);
        return ids;
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("vectors")
    void document(String title, JsonNode vector) {
        assertEquals(expected(vector), Postgres.ids(DocRecord.class, OpenPredicateSpecifications.compile(vector.get("filter"), DOCUMENT), "pets"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("vectors")
    void hybrid(String title, JsonNode vector) {
        assertEquals(expected(vector), Postgres.ids(HybridRecord.class, OpenPredicateSpecifications.compile(vector.get("filter"), HYBRID), "pets"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("vectors")
    void typed(String title, JsonNode vector) {
        typed(vector, TYPED);
    }

    /**
     * §3.5: a member named beneath an index is a path of its own, which exposing the array does
     * not expose; only a path inside a quantifier is exposed with it.
     */
    static final Map<String, Rejected> ARRAYS_ONLY_REJECTS = Map.of("b04", new Rejected(Condition.UNKNOWN_FIELD,
            "/filter/vaccinations[0].vaccine", "vaccinations[0].vaccine is not a path inside a quantifier, and is not listed"));

    @ParameterizedTest(name = "{0}")
    @MethodSource("vectors")
    void documentListingOnlyTheArrays(String title, JsonNode vector) {
        if (rejectedListingOnlyTheArrays(vector, DOCUMENT_ARRAYS_ONLY)) {
            return;
        }
        assertEquals(expected(vector),
                Postgres.ids(DocRecord.class, OpenPredicateSpecifications.compile(vector.get("filter"), DOCUMENT_ARRAYS_ONLY), "pets"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("vectors")
    void typedListingOnlyTheArrays(String title, JsonNode vector) {
        if (rejectedListingOnlyTheArrays(vector, TYPED_ARRAYS_ONLY)) {
            return;
        }
        typed(vector, TYPED_ARRAYS_ONLY);
    }

    static boolean rejectedListingOnlyTheArrays(JsonNode vector, JpaBinding<?> binding) {
        Rejected rejected = ARRAYS_ONLY_REJECTS.get(vector.get("id").asString());
        if (rejected == null) {
            return false;
        }
        Problem problem = assertThrows(Problem.class, () -> OpenPredicateSpecifications.compile(vector.get("filter"), binding), rejected.why());
        assertEquals(rejected.condition(), problem.condition(), problem.detail());
        assertEquals(rejected.pointer(), problem.pointer());
        return true;
    }

    @Test
    void theArraysOnlyBindingsListNoMemberOfAnElement() {
        assertTrue(FIELDS.contains("vaccinations.vaccine"), FIELDS.toString());
        assertTrue(ARRAYS_ONLY.contains("vaccinations") && !ARRAYS_ONLY.contains("vaccinations.vaccine"), ARRAYS_ONLY.toString());
    }

    static void typed(JsonNode vector, JpaBinding<TypedRecord> binding) {
        String id = vector.get("id").asString();
        Rejected rejected = TYPED_REJECTS.get(id);
        if (rejected != null) {
            Problem problem = assertThrows(Problem.class, () -> OpenPredicateSpecifications.compile(vector.get("filter"), binding), rejected.why());
            assertEquals(rejected.condition(), problem.condition(), problem.detail());
            assertEquals(rejected.pointer(), problem.pointer());
            return;
        }
        assertEquals(expected(vector), Postgres.ids(TypedRecord.class, OpenPredicateSpecifications.compile(vector.get("filter"), binding), null));
    }

    /**
     * Presence beyond the vectors, through positions, flags and embeddables: the typed binding
     * answers as the document does, which keeps absent and null apart by construction. Where the
     * typed binding has no absence for a column, it declines {@code $exists} instead (§4.2).
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource
    void presence(String filter) {
        JsonNode parsed = Spec.parse(filter);
        List<String> truth = Postgres.ids(DocRecord.class, OpenPredicateSpecifications.compile(parsed, DOCUMENT), "pets");
        if (filter.contains("$exists") && UNDECLARED.stream().anyMatch(path -> filter.startsWith("{\"" + path + "\"")
                || filter.startsWith("{\"$not\": {\"" + path + "\""))) {
            Problem problem = assertThrows(Problem.class, () -> OpenPredicateSpecifications.compile(parsed, TYPED));
            assertEquals(Condition.UNSUPPORTED_OPERATOR, problem.condition(), problem.detail());
            assertTrue(problem.pointer().endsWith("/$exists"), problem.pointer());
            return;
        }
        assertEquals(truth, Postgres.ids(TypedRecord.class, OpenPredicateSpecifications.compile(parsed, TYPED), null));
    }

    /** The typed binding's columns with no absence: NULL is null, and $exists is declined. */
    static final List<String> UNDECLARED = List.of("shelter.city", "vaccinations[0].vaccine");

    static Stream<String> presence() {
        List<String> out = new ArrayList<>();
        for (String path : List.of("microchip", "species", "born", "shelter.capacity", "shelter.city", "tags[0]", "tags[2]",
                "vaccinations[1]", "vaccinations[1].boosterDue", "vaccinations[0].vaccine", "$$rate", "size\\\\.raw")) {
            for (String constraint : List.of("{\"$exists\": true}", "{\"$exists\": false}", "{\"$isNull\": true}", "{\"$isNull\": false}",
                    "null", "{\"$ne\": null, \"$unknownAs\": true}")) {
                String one = "{\"" + path + "\": " + constraint + "}";
                out.add(one);
                out.add("{\"$not\": " + one + "}");
            }
        }
        out.add("{\"vaccinations\": {\"$some\": {\"boosterDue\": {\"$isNull\": false}}}}");
        out.add("{\"vaccinations\": {\"$every\": {\"boosterDue\": {\"$exists\": true}}}}");
        out.add("{\"microchip\": {\"$in\": [\"CHIP-001\", null]}}");
        out.add("{\"$not\": {\"microchip\": {\"$nin\": [\"CHIP-001\", null]}}}");
        out.add("{\"microchip\": {\"$like\": \"%\"}}");
        return out.stream();
    }

    @Test
    void theHybridBindingReadsTheTypedColumnsAndTheDocumentTheRest() {
        for (String typed : List.of("status", "weightKg", "name", "neutered")) {
            assertEquals(typed, HYBRID.attributePath(typed).orElseThrow());
        }
        assertTrue(HYBRID.attributePath("microchip").isEmpty());
        assertTrue(DOCUMENT.attributePath("status").isEmpty());
        assertEquals("rate", TYPED.attributePath("$$rate").orElseThrow());
        assertEquals("sizeRaw", TYPED.attributePath("size\\.raw").orElseThrow());
    }

    @Test
    void theExclusionsNameRealVectors() {
        Set<String> ids = vectors().map(a -> ((JsonNode) a.get()[1]).get("id").asString()).collect(Collectors.toCollection(TreeSet::new));
        assertTrue(ids.containsAll(TYPED_REJECTS.keySet()), TYPED_REJECTS.keySet() + " in " + ids);
        assertTrue(ids.containsAll(ARRAYS_ONLY_REJECTS.keySet()), ARRAYS_ONLY_REJECTS.keySet() + " in " + ids);
    }

    @Test
    void theHostileVectorsLeaveTheStoreIntact() {
        JsonNode first = Spec.json("conformance", "core.json").get("vectors").get(0);
        assertEquals(expected(first), Postgres.ids(DocRecord.class, OpenPredicateSpecifications.compile(first.get("filter"), DOCUMENT), "pets"));
        assertEquals(expected(first), Postgres.ids(TypedRecord.class, OpenPredicateSpecifications.compile(first.get("filter"), TYPED), null));
    }
}

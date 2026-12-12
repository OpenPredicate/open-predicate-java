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
 * promoted to typed columns; and typed attributes only, with no document.
 */
class ConformanceTest {

    static final List<String> SUITES = List.copyOf(OpenPredicateSpecifications.IMPLEMENTED_PROFILES);
    static final JsonNode RECORDS = Spec.json("conformance", "core.json").get("records");
    static final Set<String> FIELDS = Records.keyPaths(RECORDS);

    static final JpaBinding<DocRecord> DOCUMENT = JpaBinding.builder(DocRecord.class)
            .fields(FIELDS.toArray(String[]::new)).document("doc").build();
    static final JpaBinding<HybridRecord> HYBRID = JpaBinding.builder(HybridRecord.class)
            .fields(FIELDS.toArray(String[]::new)).document("doc").build();
    static final JpaBinding<TypedRecord> TYPED = JpaBinding.builder(TypedRecord.class)
            .fields(FIELDS.stream().filter(f -> !f.equals("notes") && !f.startsWith("notes.")).toArray(String[]::new))
            .field("$$rate", "rate")
            .field("size\\.raw", "sizeRaw")
            .build();

    /**
     * The vectors the typed binding rejects, and the problem it rejects each with. A typed
     * binding either gives the vector's answer or refuses the filter; it never answers wrongly.
     */
    record Rejected(Condition condition, String pointer, String why) {}

    static final String NOTES = "notes is a string, a number, an array, an object, a boolean and null across the records: "
            + "no typed attribute holds it, so the typed binding does not expose it";
    static final String EXISTS = "a typed attribute stores absent and null alike, so $exists cannot be answered (§4.2, "
            + "open-predicate#61 reading 2)";
    static final String STRUCTURAL = "structural equality (§5.1) of an embeddable or a collection with an object or array operand "
            + "is not implemented for typed attributes";

    static final Map<String, Rejected> TYPED_REJECTS = Map.ofEntries(
            Map.entry("c02", new Rejected(Condition.UNSUPPORTED_OPERATOR, "/filter/microchip/$exists", EXISTS)),
            Map.entry("c03", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("c04", new Rejected(Condition.UNSUPPORTED_OPERATOR, "/filter/shelter.capacity/$exists", EXISTS)),
            Map.entry("d05", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("d06", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("d07", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("d08", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("d09", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("s01", new Rejected(Condition.UNSUPPORTED_OPERATOR, "/filter/shelter/$eq", STRUCTURAL)),
            Map.entry("s02", new Rejected(Condition.UNSUPPORTED_OPERATOR, "/filter/tags/$eq", STRUCTURAL)),
            Map.entry("s03", new Rejected(Condition.UNSUPPORTED_OPERATOR, "/filter/tags/$in/0", STRUCTURAL)),
            Map.entry("s04", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("s05", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("f09", new Rejected(Condition.INVALID_OPERAND, "/filter/vaccinations/$in/0",
                    "an array attribute can never hold the string \"rabies\"; the operand is rejected at the boundary (§4.3)")),
            Map.entry("n05", new Rejected(Condition.UNKNOWN_FIELD, "/filter/notes", NOTES)),
            Map.entry("b09", new Rejected(Condition.UNSUPPORTED_OPERATOR, "/filter/vaccinations/$some/boosterDue/$exists", EXISTS)),
            Map.entry("b10", new Rejected(Condition.UNSUPPORTED_OPERATOR, "/filter/vaccinations/$some/boosterDue/$exists", EXISTS)));

    /**
     * The vectors whose answer depends on p03's microchip being absent rather than null. The typed
     * store holds both as NULL, and reports NULL as null (§4.2 requires it to say which), so for
     * the record as stored p03's microchip is null. These are the answers for that record.
     */
    static final Map<String, List<String>> TYPED_AS_STORED = Map.of(
            "c01", List.of("p02", "p03", "p06"),
            "c07", List.of("p02", "p03", "p04", "p05", "p06", "p07", "p08", "p09", "p10"));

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
        String id = vector.get("id").asString();
        Rejected rejected = TYPED_REJECTS.get(id);
        if (rejected != null) {
            Problem problem = assertThrows(Problem.class, () -> OpenPredicateSpecifications.compile(vector.get("filter"), TYPED), rejected.why());
            assertEquals(rejected.condition(), problem.condition(), problem.detail());
            assertEquals(rejected.pointer(), problem.pointer());
            return;
        }
        List<String> expected = TYPED_AS_STORED.getOrDefault(id, expected(vector));
        assertEquals(expected, Postgres.ids(TypedRecord.class, OpenPredicateSpecifications.compile(vector.get("filter"), TYPED), null));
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
        assertTrue(ids.containsAll(TYPED_AS_STORED.keySet()));
    }

    @Test
    void theHostileVectorsLeaveTheStoreIntact() {
        JsonNode first = Spec.json("conformance", "core.json").get("vectors").get(0);
        assertEquals(expected(first), Postgres.ids(DocRecord.class, OpenPredicateSpecifications.compile(first.get("filter"), DOCUMENT), "pets"));
        assertEquals(expected(first), Postgres.ids(TypedRecord.class, OpenPredicateSpecifications.compile(first.get("filter"), TYPED), null));
    }
}

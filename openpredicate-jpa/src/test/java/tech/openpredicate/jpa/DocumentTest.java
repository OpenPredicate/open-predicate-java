package tech.openpredicate.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tech.openpredicate.Condition;
import tech.openpredicate.Problem;
import tech.openpredicate.StrictJson;
import tools.jackson.databind.JsonNode;

/**
 * What the vectors do not reach, on the document binding: pattern escaping, code point order, key
 * versus index, structural equality, the allowlist inside quantifiers, and the operators and
 * operands this binding rejects rather than guesses at. A port of open-predicate-python's
 * {@code tests/test_sql.py}.
 */
class DocumentTest {

    static final JsonNode RECORDS = Spec.parse("""
            [
              {"id": "r1", "name": "a*b", "status": "x", "tags": ["Big", "small"], "items": [{"sku": "A1", "qty": 3}], "pair": ["p", "q"]},
              {"id": "r2", "name": "aXb", "status": "x", "tags": [], "items": [{"sku": "B1", "qty": 5}, {"sku": "A2", "qty": 1}], "pair": {"0": "p"}},
              {"id": "r3", "name": "A[b]?", "status": "Y", "items": []},
              {"id": "r4", "name": "z", "status": "y", "tags": ["x"], "items": [{"sku": "C1"}]}
            ]""");

    static final JsonNode ESCAPES = Spec.parse("""
            [{"id": "e1", "s": "100%"}, {"id": "e2", "s": "1000"}, {"id": "e3", "s": "a_b"}, {"id": "e4", "s": "axb"}, {"id": "e5", "s": "back\\\\slash"}]""");

    static final JsonNode STRUCTURED = Spec.parse("""
            [
              {"id": "s1", "meta": {"a": 1, "b": [1, null]}, "tags": ["Big", "small"], "items": [{"sku": "A1", "qty": 3}]},
              {"id": "s2", "meta": {"b": [1, null], "a": 1.0}, "tags": [], "items": [{"qty": 3, "sku": "A1"}, {"sku": "B"}]},
              {"id": "s3", "meta": {"a": 1}, "tags": ["x"], "items": []},
              {"id": "s4", "meta": null, "tags": ["small", "Big"]},
              {"id": "s5", "meta": {"a": "1", "b": [1, null]}},
              {"id": "s6"}
            ]""");

    static final JsonNode STRUCTURAL_FILTERS = Spec.parse("""
            [
              {"meta": {"$eq": {"a": 1, "b": [1, null]}}},
              {"meta": {"$ne": {"a": 1}}},
              {"tags": {"$eq": ["Big", "small"]}},
              {"tags": {"$in": [[], ["x"]]}},
              {"tags": {"$nin": [["x"]]}},
              {"items": {"$hasAll": [{"sku": "A1", "qty": 3}]}},
              {"items": {"$some": {"$eq": {"sku": "B"}}}},
              {"meta": {"$eq": {"a": 1, "b": [1]}}},
              {"meta": {"$eq": {"a": 1, "c": null}}}
            ]""");

    /** Member order ignored, 1 == 1.0, a nested null is a value; null and absent are UNKNOWN; arrays are order-sensitive; a shorter array, or a missing member, is unequal. */
    static final List<List<String>> STRUCTURAL_EXPECTED = List.of(
            List.of("s1", "s2"), List.of("s1", "s2", "s5"), List.of("s1"), List.of("s2", "s3"), List.of("s1", "s2", "s4"),
            List.of("s1", "s2"), List.of("s2"), List.of(), List.of());

    static JpaBinding<DocRecord> records;
    static JpaBinding<HybridRecord> hybrid;
    static JpaBinding<DocRecord> escapes;
    static JpaBinding<DocRecord> structured;
    static JpaBinding<DocRecord> unicode;
    static JpaBinding<HybridRecord> unicodeHybrid;

    @BeforeAll
    static void load() {
        Records.load("records", RECORDS, true, false);
        Records.load("escapes", ESCAPES, false, false);
        Records.load("structured", STRUCTURED, false, false);
        Records.load("unicode", UNICODE, true, false);
        unicode = binding(UNICODE);
        unicodeHybrid = JpaBinding.builder(HybridRecord.class).fields("name").document("doc").build();
        records = binding(RECORDS);
        hybrid = JpaBinding.builder(HybridRecord.class).fields(Records.keyPaths(RECORDS).toArray(String[]::new)).document("doc").build();
        escapes = binding(ESCAPES);
        structured = binding(STRUCTURED);
    }

    static JpaBinding<DocRecord> binding(JsonNode records) {
        return JpaBinding.builder(DocRecord.class).fields(Records.keyPaths(records).toArray(String[]::new)).document("doc").build();
    }

    static List<String> search(JpaBinding<DocRecord> binding, String dataset, String filter) {
        return Postgres.ids(DocRecord.class, OpenPredicateSpecifications.compile(Spec.parse(filter), binding), dataset);
    }

    static Stream<Arguments> matches() {
        return Stream.of(
                Arguments.of("{\"name\": {\"$like\": \"a*b\"}}", List.of("r1")), // * is literal in a $like pattern
                Arguments.of("{\"name\": {\"$like\": \"a_b\"}}", List.of("r1", "r2")),
                Arguments.of("{\"name\": {\"$like\": \"A[b]?\"}}", List.of("r3")), // [ and ? are literal too
                Arguments.of("{\"name\": {\"$like\": \"axb\"}}", List.of()), // case-sensitive
                Arguments.of("{\"name\": {\"$ilike\": \"AXB\"}}", List.of("r2")),
                Arguments.of("{\"name\": {\"$contains\": \"*\"}}", List.of("r1")),
                Arguments.of("{\"name\": {\"$endsWith\": \"?\"}}", List.of("r3")),
                Arguments.of("{\"name\": {\"$startsWith\": \"\"}}", List.of("r1", "r2", "r3", "r4")),
                // §5.9: one element has to satisfy both conditions; two $some clauses may use different ones.
                Arguments.of("{\"items\": {\"$some\": {\"sku\": {\"$startsWith\": \"A\"}, \"qty\": {\"$gt\": 2}}}}", List.of("r1")),
                Arguments.of("{\"$and\": [{\"items\": {\"$some\": {\"sku\": {\"$startsWith\": \"A\"}}}}, {\"items\": {\"$some\": {\"qty\": {\"$gt\": 2}}}}]}",
                        List.of("r1", "r2")),
                Arguments.of("{\"tags\": {\"$every\": {\"$ne\": \"x\"}}}", List.of("r1", "r2")), // r3 has no tags: UNKNOWN, not vacuous
                Arguments.of("{\"tags\": {\"$size\": 0}}", List.of("r2")),
                // §5.8: two-valued over elements. r4's only item has no qty, so its condition is
                // UNKNOWN, which does not satisfy $every; r3's empty array satisfies it vacuously.
                Arguments.of("{\"items\": {\"$every\": {\"qty\": {\"$gt\": 0}}}}", List.of("r1", "r2", "r3")),
                Arguments.of("{\"items\": {\"$some\": {\"qty\": {\"$gt\": 0}}}}", List.of("r1", "r2")),
                // ...and the UNKNOWN does not escape the quantifier: NOT of a two-valued $every is TRUE for r4.
                Arguments.of("{\"$not\": {\"items\": {\"$every\": {\"qty\": {\"$gt\": 0}}}}}", List.of("r4")),
                // §5.2: code point order, whatever the database's collation. Under en_US, "A[b]?"
                // sorts after "a" and "a*b" before "Z".
                Arguments.of("{\"name\": {\"$lt\": \"a\"}}", List.of("r3")),
                Arguments.of("{\"name\": {\"$gt\": \"Z\"}}", List.of("r1", "r2", "r4")),
                Arguments.of("{\"status\": {\"$lt\": \"x\"}}", List.of("r3")),
                // §3.4: a key needs an object and an index an array.
                Arguments.of("{\"pair[0]\": \"p\"}", List.of("r1")),
                Arguments.of("{\"pair.0\": \"p\"}", List.of("r2")),
                // A quantifier or $size on a value that is not an array is UNKNOWN, never an error.
                Arguments.of("{\"name\": {\"$some\": {\"$eq\": \"z\"}}}", List.of()),
                Arguments.of("{\"$not\": {\"name\": {\"$size\": 1}}}", List.of()),
                Arguments.of("{\"pair\": {\"$size\": 2}}", List.of("r1")),
                // §4.6: $unknownAs resolves the constraint after its $not, and is scoped per element.
                Arguments.of("{\"tags\": {\"$every\": {\"$ne\": \"x\"}, \"$unknownAs\": true}}", List.of("r1", "r2", "r3")),
                Arguments.of("{\"items\": {\"$every\": {\"qty\": {\"$gt\": 0, \"$unknownAs\": true}}}}", List.of("r1", "r2", "r3", "r4")),
                Arguments.of("{\"tags\": {\"$every\": {\"$ne\": \"x\"}, \"$unknownAs\": false}}", List.of("r1", "r2")),
                // §4.2: $eq null is UNKNOWN for an absent path, so neither it nor its negation selects r3.
                Arguments.of("{\"tags\": {\"$ne\": null}}", List.of("r1", "r2", "r4")),
                Arguments.of("{\"$not\": {\"tags\": null}}", List.of("r1", "r2", "r4")),
                // §5.3: bounds of different types are UNKNOWN, even where one bound alone would decide.
                Arguments.of("{\"name\": {\"$nbetween\": [\"b\", 1]}}", List.of()),
                Arguments.of("{\"name\": {\"$between\": [\"b\", 1], \"$unknownAs\": true}}", List.of("r1", "r2", "r3", "r4")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("matches")
    void matches(String filter, List<String> ids) {
        assertEquals(ids, search(records, "records", filter));
    }

    @Test
    void aTypedStringColumnOrdersByCodePointToo() {
        assertEquals(List.of("r3"), Postgres.ids(HybridRecord.class,
                OpenPredicateSpecifications.compile(Spec.parse("{\"status\": {\"$lt\": \"x\"}}"), hybrid), "records"));
        assertEquals("status", hybrid.attributePath("status").orElseThrow());
    }

    /** Characters outside the Basic Multilingual Plane: a character is a code point, not a UTF-16 unit. */
    static final JsonNode UNICODE = Spec.parse("""
            [{"id": "u1", "name": "xa\uD83D\uDE00"}, {"id": "u2", "name": "\uD83D\uDE00"}, {"id": "u3", "name": "\uFB00"}]""");

    static Stream<Arguments> unicode() {
        return Stream.of(
                Arguments.of("{\"name\": {\"$endsWith\": \"a\uD83D\uDE00\"}}", List.of("u1")),
                Arguments.of("{\"name\": {\"$like\": \"_\"}}", List.of("u2", "u3")),
                Arguments.of("{\"name\": {\"$like\": \"__\"}}", List.of()),
                // U+FB00 is before U+1F600 by code point, after it by UTF-16 unit.
                Arguments.of("{\"name\": {\"$lt\": \"\uD83D\uDE00\"}}", List.of("u1", "u3")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unicode")
    void unicodeInTheDocument(String filter, List<String> ids) {
        assertEquals(ids, search(unicode, "unicode", filter));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unicode")
    void unicodeInATypedColumn(String filter, List<String> ids) {
        assertEquals("name", unicodeHybrid.attributePath("name").orElseThrow());
        assertEquals(ids, Postgres.ids(HybridRecord.class, OpenPredicateSpecifications.compile(Spec.parse(filter), unicodeHybrid), "unicode"));
    }

    static Stream<Arguments> escaped() {
        return Stream.of(
                Arguments.of("{\"s\": {\"$like\": \"100\\\\%\"}}", List.of("e1")),
                Arguments.of("{\"s\": {\"$like\": \"100%\"}}", List.of("e1", "e2")),
                Arguments.of("{\"s\": {\"$like\": \"a\\\\_b\"}}", List.of("e3")),
                Arguments.of("{\"s\": {\"$like\": \"a_b\"}}", List.of("e3", "e4")),
                Arguments.of("{\"s\": {\"$like\": \"back\\\\\\\\slash\"}}", List.of("e5")),
                Arguments.of("{\"s\": {\"$ilike\": \"A\\\\_B\"}}", List.of("e3")),
                Arguments.of("{\"s\": {\"$contains\": \"_\"}}", List.of("e3")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("escaped")
    void likeEscapes(String filter, List<String> ids) {
        assertEquals(ids, search(escapes, "escapes", filter));
    }

    static Stream<Arguments> structural() {
        List<Arguments> out = new ArrayList<>();
        for (int i = 0; i < STRUCTURAL_FILTERS.size(); i++) {
            out.add(Arguments.of(STRUCTURAL_FILTERS.get(i).toString(), STRUCTURAL_EXPECTED.get(i)));
        }
        return out.stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("structural")
    void structuralEquality(String filter, List<String> ids) {
        assertEquals(ids, search(structured, "structured", filter));
    }

    /** The answers above are the specification's example evaluator's, when Node is installed. */
    @Test
    void structuralEqualityAgreesWithTheSpecificationsExampleEvaluator() throws IOException, InterruptedException {
        java.nio.file.Path evaluator = Spec.path("examples", "http-server", "evaluate.mjs");
        assumeTrue(java.nio.file.Files.exists(evaluator), "no example evaluator");
        String script = "import { evaluate } from " + StrictJson.MAPPER.writeValueAsString(evaluator.toUri().toString()) + ";"
                + "const records = " + STRUCTURED + "; const filters = " + STRUCTURAL_FILTERS + ";"
                + "console.log(JSON.stringify(filters.map((f) => evaluate(records, f).map((r) => r.id).sort())));";
        Process node;
        try {
            node = new ProcessBuilder("node", "--input-type=module", "-e", script).redirectErrorStream(true).start();
        } catch (IOException noNode) {
            assumeTrue(false, "the specification's evaluator is JavaScript, and node is not installed");
            return;
        }
        String output = new String(node.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        assertEquals(0, node.waitFor(), output);
        JsonNode theirs = Spec.parse(output);
        for (int i = 0; i < STRUCTURAL_FILTERS.size(); i++) {
            List<String> ids = new ArrayList<>();
            theirs.get(i).forEach(id -> ids.add(id.asString()));
            assertEquals(STRUCTURAL_EXPECTED.get(i), ids, STRUCTURAL_FILTERS.get(i).toString());
            assertEquals(ids, search(structured, "structured", STRUCTURAL_FILTERS.get(i).toString()));
        }
    }

    static Problem problem(String filter, JpaBinding<?> binding) {
        return assertThrows(Problem.class, () -> OpenPredicateSpecifications.compile(Spec.parse(filter), binding));
    }

    static Problem problem(String filter, JpaBinding<?> binding, Options options) {
        return assertThrows(Problem.class, () -> OpenPredicateSpecifications.compile(Spec.parse(filter), binding, options));
    }

    static final JpaBinding<DocRecord> DOCUMENT = JpaBinding.builder(DocRecord.class)
            .fields("name", "items", "shelter.*").document("doc").build();

    @Test
    void theAllowlistIsEnforcedAtEveryDepth() {
        Problem p = problem("{\"secret\": 1}", DOCUMENT);
        assertEquals(Condition.UNKNOWN_FIELD, p.condition());
        assertEquals("/filter/secret", p.pointer());
        assertEquals(List.of("items", "name", "shelter.*"), p.extra().get("queryableFields"));
        p = problem("{\"$or\": [{\"name\": \"a\"}, {\"secret\": 1}]}", DOCUMENT);
        assertEquals("/filter/$or/1/secret", p.pointer());
        // Inside a quantifier, exposing items exposes its elements' members (§3.5), at any depth and through $not.
        assertEquals(List.of("r1"), search(DOCUMENT, "records", "{\"items\": {\"$some\": {\"sku\": \"A1\"}}}"));
        OpenPredicateSpecifications.compile(Spec.parse("{\"items\": {\"$every\": {\"$not\": {\"sku\": \"A1\"}}}}"), DOCUMENT);
        // ...unless one is excluded: that one is unknown, and what it could have named are the members
        // of items' elements the binding lists, as written there (§8). Which members a document's
        // elements hold, only the filter schema knows.
        JpaBinding<DocRecord> excluded = JpaBinding.builder(DocRecord.class)
                .fields("items", "items.sku", "items.qty", "name").exclude("items.cost").document("doc").build();
        p = problem("{\"items\": {\"$size\": 1, \"$not\": {\"$some\": {\"cost\": 1}}}}", excluded);
        assertEquals(Condition.UNSUPPORTED_OPERATOR, p.condition()); // items holds a private member: $some would compare it
        p = problem("{\"items[0].cost\": 1}", excluded);
        assertEquals(Condition.UNKNOWN_FIELD, p.condition());
        assertEquals(List.of("items", "items.qty", "items.sku", "name"), p.extra().get("queryableFields"));
        // The record's own "sku" is not "items.sku" either.
        p = problem("{\"sku\": \"A1\"}", JpaBinding.builder(DocRecord.class).fields("items.sku").document("doc").build());
        assertEquals("/filter/sku", p.pointer());
        OpenPredicateSpecifications.compile(Spec.parse("{\"shelter.city\": \"Athens\", \"shelter.address.street\": \"x\"}"), DOCUMENT);
        OpenPredicateSpecifications.compile(Spec.parse("{\"items[0]\": {\"$eq\": {\"sku\": \"A1\"}}}"), DOCUMENT); // §3.5: exposing items exposes items[0]
        assertEquals("/filter/items[0].sku", problem("{\"items[0].sku\": \"A1\"}", DOCUMENT).pointer()); // ...but not a member beneath it
    }

    @Test
    void anOperatorOutsideTheProfilesIsRefusedNotDropped() {
        Options core = Options.builder().profiles(Set.of("core")).build();
        Problem p = problem("{\"name\": {\"$like\": \"a%\"}}", DOCUMENT, core);
        assertEquals(Condition.UNSUPPORTED_OPERATOR, p.condition());
        assertEquals("/filter/name/$like", p.pointer());
        p = problem("{\"$and\": [{\"items\": {\"$some\": {\"$eq\": 1}}}]}", DOCUMENT, core);
        assertEquals("/filter/$and/0/items/$some", p.pointer());
        p = problem("{\"items\": {\"$size\": {\"$between\": [1, 2]}}}", DOCUMENT, Options.builder().profiles("collections").build());
        assertEquals("/filter/items/$size/$between", p.pointer());
        // The profiles the language has and this compiler does not implement.
        for (String filter : List.of("{\"name\": {\"$regex\": \"^a\"}}", "{\"name\": {\"$type\": \"string\"}}", "{\"name\": {\"$search\": \"a\"}}")) {
            assertEquals(Condition.UNSUPPORTED_OPERATOR, problem(filter, DOCUMENT).condition(), filter);
        }
        // A reference is refused rather than compared as an object.
        p = problem("{\"name\": {\"$eq\": {\"$field\": \"items\"}}}", DOCUMENT);
        assertEquals(Condition.UNSUPPORTED_OPERATOR, p.condition());
        assertEquals("/filter/name/$eq/$field", p.pointer());
        assertEquals("/filter/name/$in/0/$literal", problem("{\"name\": {\"$in\": [{\"$literal\": 1}]}}", DOCUMENT).pointer());
        // A misspelled operator is not an operator at all.
        assertEquals(Condition.MALFORMED_QUERY, problem("{\"name\": {\"$eqq\": 1}}", DOCUMENT).condition());
        assertEquals(Condition.MALFORMED_QUERY, problem("{\"$eq\": 1}", DOCUMENT).condition());
        assertThrows(IllegalArgumentException.class, () -> Options.builder().profiles("regex"));
    }

    @Test
    void thePointerPrefixIsTheCallers() {
        Problem p = problem("{\"secret\": 1}", DOCUMENT, Options.builder().pointerPrefix("/query/where").build());
        assertEquals("/query/where/secret", p.pointer());
        assertEquals("/a~1b", problem("{\"a/b\": 1}", DOCUMENT, Options.builder().pointerPrefix("").build()).pointer());
    }

    @Test
    void theElementOfAQuantifierIsAlwaysPresent() {
        // §4.2: $exists is total, and an element is there; r3's items are empty.
        assertEquals(List.of("r1", "r2", "r4"), search(records, "records", "{\"items\": {\"$some\": {\"$exists\": true}}}"));
        assertEquals(List.of("r3"), search(records, "records", "{\"items\": {\"$every\": {\"$exists\": false}}}"));
        assertEquals(List.of(), search(records, "records", "{\"items\": {\"$some\": {\"$exists\": false}}}"));
    }

    @Test
    void paths() {
        assertEquals(List.of("shelter", "city"), Paths.parse("shelter.city"));
        assertEquals(List.of("vaccinations", 0, "vaccine"), Paths.parse("vaccinations[0].vaccine"));
        assertEquals(List.of("size.raw"), Paths.parse("size\\.raw"));
        assertEquals(List.of("$rate"), Paths.parse("$$rate"));
        assertEquals(List.of("a[b]", "c\\d"), Paths.parse("a\\[b\\].c\\\\d"));
        assertEquals(List.of("m", 0, 1), Paths.parse("m[0][1]"));
        assertEquals("$$rate", Paths.keyForm(Paths.parse("$$rate")));
        assertEquals("a\\[b\\].c\\\\d", Paths.keyForm(Paths.parse("a\\[b\\].c\\\\d")));
        assertEquals("items.sku", Paths.keyForm(Paths.parse("items[0].sku")));
        for (String bad : List.of("", "$rate", "a..b", "a.", ".a", "a[x]", "a[0", "a]", "a\\b", "a.[0]", "a[0]b")) {
            assertThrows(IllegalArgumentException.class, () -> Paths.parse(bad), bad);
        }
    }
}

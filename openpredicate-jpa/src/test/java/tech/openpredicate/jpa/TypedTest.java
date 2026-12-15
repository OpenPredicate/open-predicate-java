package tech.openpredicate.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.data.jpa.domain.Specification;
import tech.openpredicate.Condition;
import tech.openpredicate.Problem;
import tools.jackson.databind.JsonNode;

/**
 * Typed attributes of an entity mapped as an application would map it: an enum stored by name, a
 * date, a decimal, an embeddable, an association that may be null, an {@code @ElementCollection}
 * set and a {@code @OneToMany} list.
 */
class TypedTest {

    static final JpaBinding<Pet> PETS = JpaBinding.builder(Pet.class)
            .fields("name", "species", "status", "born", "weightKg", "age", "microchip", "shelter.*", "owner.name", "tags", "vaccinations",
                    "vaccinations.vaccine", "vaccinations.administeredAt", "vaccinations.boosterDue")
            .field("chip", "microchip")
            .build();

    /** The same, where NULL is absent for some of them: three basic attributes, an embeddable and what is in it, and an association's. */
    static final JpaBinding<Pet> ABSENT = JpaBinding.builder(Pet.class)
            .fields(PETS.fields().toArray(String[]::new))
            .field("chip", "microchip")
            .absentWhenNull("microchip", "born", "vaccinations.boosterDue", "shelter", "shelter.city", "owner.name")
            .build();

    /** The same, with a presence flag on microchip: Ada's is false over a stale value, Bruno's true over NULL. */
    static final JpaBinding<Pet> FLAGGED = JpaBinding.builder(Pet.class)
            .fields(PETS.fields().toArray(String[]::new))
            .field("chip", "microchip")
            .presence("microchip", "microchipRecorded")
            .build();

    @BeforeAll
    static void load() {
        Postgres.transaction(em -> {
            Owner olga = new Owner("o1", "Olga");
            em.persist(olga);

            Pet ada = new Pet("t1", "Ada", Pet.Status.AVAILABLE);
            ada.born = LocalDate.parse("2020-03-01");
            ada.weightKg = new BigDecimal("4.2");
            ada.age = 5;
            ada.microchip = "CHIP-1";
            ada.microchipRecorded = false;
            ada.shelter = new Pet.Shelter("North", "Athens");
            ada.owner = olga;
            ada.tags.addAll(List.of("calm", "indoor"));
            ada.vaccinated("rabies", "2024-01-10T09:00:00Z", "2025-01-10");
            em.persist(ada);

            Pet bruno = new Pet("t2", "bruno", Pet.Status.PENDING);
            bruno.born = LocalDate.parse("2018-07-15");
            bruno.weightKg = new BigDecimal("22.5");
            bruno.age = 7;
            bruno.shelter = new Pet.Shelter("South", "Patras");
            bruno.microchipRecorded = true;
            bruno.tags.add("loud");
            bruno.vaccinated("distemper", "2023-05-02T12:00:00Z", null);
            bruno.vaccinated("rabies", "2024-06-01T08:30:00Z", "2025-06-01");
            em.persist(bruno);

            Pet cleo = new Pet("t3", "Cleo", Pet.Status.SOLD);
            cleo.owner = olga;
            em.persist(cleo);
        });
    }

    static List<String> search(String filter) {
        return search(filter, PETS);
    }

    static List<String> search(String filter, JpaBinding<Pet> binding) {
        Specification<Pet> spec = OpenPredicateSpecifications.compile(Spec.parse(filter), binding);
        return Postgres.ids(Pet.class, spec, null).stream().filter(id -> id.startsWith("t")).toList();
    }

    static Stream<Arguments> answers() {
        return Stream.of(
                // An enum by name, whether it is stored by name or by ordinal; ordered by code point.
                Arguments.of("{\"status\": \"AVAILABLE\"}", List.of("t1")),
                Arguments.of("{\"status\": {\"$in\": [\"PENDING\", \"SOLD\"]}}", List.of("t2", "t3")),
                Arguments.of("{\"status\": {\"$lt\": \"PENDING\"}}", List.of("t1")),
                Arguments.of("{\"status\": {\"$gte\": \"B\"}}", List.of("t2", "t3")),
                Arguments.of("{\"status\": {\"$like\": \"%E%\"}}", List.of("t1", "t2")), // AVAILABLE ends with one
                Arguments.of("{\"status\": {\"$ilike\": \"s%\"}}", List.of("t3")),
                Arguments.of("{\"status\": {\"$startsWith\": \"Z\"}}", List.of()),
                Arguments.of("{\"status\": {\"$ne\": \"SOLD\"}}", List.of("t1", "t2")),
                // A date, compared chronologically.
                Arguments.of("{\"born\": {\"$gte\": \"2019-01-01\"}}", List.of("t1")),
                Arguments.of("{\"born\": {\"$between\": [\"2018-07-15\", \"2020-03-01\"]}}", List.of("t1", "t2")),
                Arguments.of("{\"born\": {\"$not\": {\"$eq\": \"2020-03-01\"}}}", List.of("t2")), // t3's NULL is UNKNOWN
                // A decimal, and an integer compared with a number that is not one.
                Arguments.of("{\"weightKg\": 4.2}", List.of("t1")),
                Arguments.of("{\"weightKg\": {\"$gt\": 4.20000001}}", List.of("t2")),
                Arguments.of("{\"age\": {\"$gt\": 5.5}}", List.of("t2")),
                Arguments.of("{\"age\": {\"$gte\": 5.5}}", List.of("t2")),
                Arguments.of("{\"age\": {\"$lt\": 5.5}}", List.of("t1")),
                Arguments.of("{\"age\": {\"$lte\": 5.0}}", List.of("t1")),
                Arguments.of("{\"age\": {\"$gt\": 4.5}}", List.of("t1", "t2")),
                Arguments.of("{\"age\": {\"$lte\": 6.5}}", List.of("t1")),
                Arguments.of("{\"age\": 5.0}", List.of("t1")),
                Arguments.of("{\"age\": 5.5}", List.of()),
                Arguments.of("{\"$not\": {\"age\": 5.5}}", List.of("t1", "t2")), // never equal: FALSE, but UNKNOWN for t3
                Arguments.of("{\"age\": {\"$gt\": 1e30}}", List.of()),
                Arguments.of("{\"age\": {\"$lt\": 1e30}}", List.of("t1", "t2")),
                Arguments.of("{\"$not\": {\"age\": {\"$gt\": 1e30}}}", List.of("t1", "t2")),
                Arguments.of("{\"age\": {\"$gt\": -1e30, \"$unknownAs\": false}}", List.of("t1", "t2")),
                // A string operator on a number is UNKNOWN, not an error.
                Arguments.of("{\"age\": {\"$like\": \"5\"}}", List.of()),
                Arguments.of("{\"$not\": {\"age\": {\"$like\": \"5\"}}}", List.of()),
                // NULL is reported as null (§4.2): absent and null are stored alike.
                Arguments.of("{\"microchip\": {\"$isNull\": true}}", List.of("t2", "t3")),
                Arguments.of("{\"microchip\": null}", List.of("t2", "t3")),
                Arguments.of("{\"chip\": {\"$isNull\": false}}", List.of("t1")),
                Arguments.of("{\"microchip\": {\"$startsWith\": \"\"}}", List.of("t1")), // TRUE for any string; NULL is UNKNOWN
                Arguments.of("{\"microchip\": {\"$ne\": \"CHIP-1\", \"$unknownAs\": true}}", List.of("t2", "t3")),
                // NULL is null; $exists is declined (BindingTest), since NULL could as well be absent (§4.2).
                // A null embeddable or association: t3 has no shelter, t2 no owner. A path into one reaches nothing (§3.4).
                Arguments.of("{\"shelter.city\": {\"$isNull\": true}}", List.of()),
                Arguments.of("{\"$not\": {\"shelter.city\": {\"$isNull\": true}}}", List.of("t1", "t2")), // t3 is UNKNOWN
                Arguments.of("{\"$not\": {\"owner.name\": {\"$isNull\": false}}}", List.of()),
                Arguments.of("{\"shelter\": {\"$isNull\": true}}", List.of("t3")),
                Arguments.of("{\"shelter\": null}", List.of("t3")),
                Arguments.of("{\"shelter\": {\"$isNull\": false}}", List.of("t1", "t2")),
                // A collection is always there, and so is an element of one.
                Arguments.of("{\"tags\": {\"$exists\": true}}", List.of("t1", "t2", "t3")),
                Arguments.of("{\"tags\": {\"$some\": {\"$exists\": true}}}", List.of("t1", "t2")),
                Arguments.of("{\"tags\": {\"$every\": {\"$exists\": false}}}", List.of("t3")), // vacuously
                Arguments.of("{\"vaccinations\": {\"$some\": {\"$isNull\": false}}}", List.of("t1", "t2")),
                // An embeddable, and an association that is a left join: t2 has no owner.
                Arguments.of("{\"shelter.city\": \"Athens\"}", List.of("t1")),
                Arguments.of("{\"owner.name\": \"Olga\"}", List.of("t1", "t3")),
                Arguments.of("{\"owner.name\": {\"$ne\": \"Olga\", \"$unknownAs\": true}}", List.of("t2")),
                Arguments.of("{\"$or\": [{\"owner.name\": \"Olga\"}, {\"shelter.city\": \"Patras\"}]}", List.of("t1", "t2", "t3")),
                // An @ElementCollection of strings.
                Arguments.of("{\"tags\": {\"$some\": {\"$in\": [\"indoor\", \"loud\"]}}}", List.of("t1", "t2")),
                Arguments.of("{\"tags\": {\"$every\": {\"$ne\": \"loud\"}}}", List.of("t1", "t3")), // t3's empty set, vacuously
                Arguments.of("{\"tags\": {\"$every\": {\"$like\": \"%o%\"}}}", List.of("t2", "t3")),
                Arguments.of("{\"tags\": {\"$hasAll\": [\"calm\", \"indoor\"]}}", List.of("t1")),
                Arguments.of("{\"tags\": {\"$hasAll\": [\"calm\", \"loud\"]}}", List.of()),
                Arguments.of("{\"tags\": {\"$size\": 0}}", List.of("t3")),
                Arguments.of("{\"tags\": {\"$size\": {\"$gte\": 1}}}", List.of("t1", "t2")),
                Arguments.of("{\"tags\": {\"$isNull\": false}}", List.of("t1", "t2", "t3")), // a collection is never null
                // A @OneToMany: each quantifier chooses its own element (§5.9).
                Arguments.of("{\"vaccinations\": {\"$some\": {\"vaccine\": \"distemper\", \"administeredAt\": {\"$gte\": \"2024-01-01T00:00:00Z\"}}}}",
                        List.of()),
                Arguments.of("{\"$and\": [{\"vaccinations\": {\"$some\": {\"vaccine\": \"distemper\"}}}, "
                        + "{\"vaccinations\": {\"$some\": {\"administeredAt\": {\"$gte\": \"2024-01-01T00:00:00Z\"}}}}]}", List.of("t2")),
                Arguments.of("{\"vaccinations\": {\"$some\": {\"vaccine\": \"rabies\", \"boosterDue\": {\"$lt\": \"2025-03-01\"}}}}", List.of("t1")),
                // Two-valued over elements: t2's distemper has no booster, which does not satisfy $every.
                Arguments.of("{\"vaccinations\": {\"$every\": {\"boosterDue\": {\"$gte\": \"2025-01-01\"}}}}", List.of("t1", "t3")),
                Arguments.of("{\"vaccinations\": {\"$every\": {\"boosterDue\": {\"$gte\": \"2025-01-01\", \"$unknownAs\": true}}}}",
                        List.of("t1", "t2", "t3")),
                Arguments.of("{\"vaccinations\": {\"$some\": {\"$or\": [{\"vaccine\": \"parvo\"}, {\"boosterDue\": {\"$isNull\": true}}]}}}", List.of("t2")),
                Arguments.of("{\"vaccinations\": {\"$size\": 2}}", List.of("t2")),
                Arguments.of("{\"$not\": {\"vaccinations\": {\"$some\": {\"vaccine\": \"rabies\"}}}}", List.of("t3")),
                // A quantifier on something that is not a collection is UNKNOWN.
                Arguments.of("{\"name\": {\"$some\": {\"$eq\": \"Ada\"}}}", List.of()),
                Arguments.of("{\"$not\": {\"name\": {\"$size\": 3}}}", List.of()),
                // A key into a collection, outside a quantifier, resolves to nothing (§3.4).
                Arguments.of("{\"vaccinations.vaccine\": \"rabies\"}", List.of()),
                Arguments.of("{\"$not\": {\"vaccinations.vaccine\": \"rabies\"}}", List.of()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("answers")
    void answers(String filter, List<String> ids) {
        assertEquals(ids, search(filter));
    }

    static Stream<Arguments> absentWhenNull() {
        return Stream.of(
                Arguments.of("{\"microchip\": {\"$exists\": true}}", List.of("t1")),
                Arguments.of("{\"chip\": {\"$exists\": false}}", List.of("t2", "t3")),
                // Never null: $isNull is FALSE where the member is there and UNKNOWN where it is not.
                Arguments.of("{\"microchip\": {\"$isNull\": true}}", List.of()),
                Arguments.of("{\"microchip\": null}", List.of()),
                Arguments.of("{\"$not\": {\"microchip\": {\"$isNull\": true}}}", List.of("t1")),
                Arguments.of("{\"microchip\": {\"$isNull\": false}}", List.of("t1")),
                Arguments.of("{\"born\": {\"$exists\": false}}", List.of("t3")),
                Arguments.of("{\"vaccinations\": {\"$some\": {\"boosterDue\": {\"$exists\": false}}}}", List.of("t2")),
                Arguments.of("{\"vaccinations\": {\"$every\": {\"boosterDue\": {\"$exists\": true}}}}", List.of("t1", "t3")),
                Arguments.of("{\"vaccinations\": {\"$some\": {\"boosterDue\": {\"$isNull\": true}}}}", List.of()),
                // A NULL embeddable or association is absent, and so is a path into it (§3.4).
                Arguments.of("{\"shelter\": {\"$exists\": true}}", List.of("t1", "t2")),
                Arguments.of("{\"shelter\": {\"$isNull\": true}}", List.of()),
                Arguments.of("{\"$not\": {\"shelter\": {\"$isNull\": true}}}", List.of("t1", "t2")), // t3 is UNKNOWN
                Arguments.of("{\"shelter.city\": {\"$exists\": false}}", List.of("t3")),
                Arguments.of("{\"shelter.city\": {\"$exists\": true}}", List.of("t1", "t2")),
                Arguments.of("{\"owner.name\": {\"$exists\": false}}", List.of("t2")),
                // Comparisons are as before: UNKNOWN either way.
                Arguments.of("{\"microchip\": {\"$ne\": \"CHIP-1\", \"$unknownAs\": true}}", List.of("t2", "t3")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("absentWhenNull")
    void absentWhenNull(String filter, List<String> ids) {
        assertEquals(ids, search(filter, ABSENT));
    }

    static Stream<Arguments> flagged() {
        return Stream.of(
                Arguments.of("{\"microchip\": {\"$exists\": true}}", List.of("t2")),
                Arguments.of("{\"microchip\": {\"$exists\": false}}", List.of("t1", "t3")),
                Arguments.of("{\"microchip\": {\"$isNull\": true}}", List.of("t2")),
                // A member the flag says is absent holds no value, whatever its column does.
                Arguments.of("{\"microchip\": \"CHIP-1\"}", List.of()),
                Arguments.of("{\"microchip\": {\"$like\": \"%\"}}", List.of()),
                Arguments.of("{\"microchip\": {\"$ne\": \"CHIP-1\", \"$unknownAs\": true}}", List.of("t1", "t2", "t3")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("flagged")
    void flagged(String filter, List<String> ids) {
        assertEquals(ids, search(filter, FLAGGED));
    }

    @Test
    void omitAbsentShowsTheRecordTheFilterSaw() {
        JsonNode ada = Spec.parse("""
                {"microchip": "CHIP-1", "microchipRecorded": false, "born": null,
                 "vaccinations": [{"vaccine": "rabies", "boosterDue": null}, {"vaccine": "parvo", "boosterDue": "2025-01-01"}]}""");
        assertEquals(Spec.parse("""
                {"microchip": "CHIP-1", "microchipRecorded": false,
                 "vaccinations": [{"vaccine": "rabies"}, {"vaccine": "parvo", "boosterDue": "2025-01-01"}]}"""),
                ABSENT.omitAbsent(ada.deepCopy()));
        assertEquals(Spec.parse("""
                {"born": null, "vaccinations": [{"vaccine": "rabies", "boosterDue": null}, {"vaccine": "parvo", "boosterDue": "2025-01-01"}]}"""),
                FLAGGED.omitAbsent(ada.deepCopy()));
        JsonNode bruno = Spec.parse("{\"microchip\": null, \"microchipRecorded\": true}");
        assertEquals(Spec.parse("{\"microchip\": null}"), FLAGGED.omitAbsent(bruno));
    }

    @Test
    void anAbsenceIsDeclaredOnABasicFieldOfTheBinding() {
        assertEquals(List.of(new JpaBinding.Absence("microchip", "microchip", null), new JpaBinding.Absence("born", "born", null),
                new JpaBinding.Absence("vaccinations.boosterDue", "vaccinations.boosterDue", null), new JpaBinding.Absence("shelter", "shelter", null),
                new JpaBinding.Absence("shelter.city", "shelter.city", null), new JpaBinding.Absence("owner.name", "owner.name", null)),
                ABSENT.absences());
        assertEquals(List.of(new JpaBinding.Absence("chip", "microchip", null)),
                JpaBinding.builder(Pet.class).field("chip", "microchip").absentWhenNull("chip").build().absences());
        assertEquals(List.of(), PETS.absences());
        for (java.util.function.Consumer<JpaBinding.Builder<Pet>> wrong : List.<java.util.function.Consumer<JpaBinding.Builder<Pet>>>of(
                b -> b.absentWhenNull("colour"),                   // not a field
                b -> b.absentWhenNull("species"),                  // not among these fields
                b -> b.presence("shelter", "microchipRecorded"),   // a flag on an embeddable
                b -> b.absentWhenNull("tags"),                     // a collection
                b -> b.absentWhenNull("vaccinations[0].boosterDue"), // a position
                b -> b.presence("microchip", "name"),              // not a boolean
                b -> b.presence("microchip", "nothing"))) {        // not an attribute
            JpaBinding.Builder<Pet> builder = JpaBinding.builder(Pet.class).fields("name", "microchip", "shelter.*", "tags", "vaccinations.*");
            wrong.accept(builder);
            assertThrows(IllegalArgumentException.class, builder::build);
        }
    }

    static Problem problem(String filter) {
        return assertThrows(Problem.class, () -> OpenPredicateSpecifications.compile(Spec.parse(filter), PETS));
    }

    static Stream<Arguments> rejections() {
        return Stream.of(
                // §4.3: an operand the attribute could never hold is rejected at the boundary.
                Arguments.of("{\"name\": 3}", Condition.INVALID_OPERAND, "/filter/name"),
                Arguments.of("{\"age\": {\"$gt\": \"5\"}}", Condition.INVALID_OPERAND, "/filter/age/$gt"),
                Arguments.of("{\"status\": \"Available\"}", Condition.INVALID_OPERAND, "/filter/status"),
                Arguments.of("{\"status\": {\"$in\": [\"SOLD\", \"LOST\"]}}", Condition.INVALID_OPERAND, "/filter/status/$in/1"),
                Arguments.of("{\"born\": {\"$gte\": \"yesterday\"}}", Condition.INVALID_OPERAND, "/filter/born/$gte"),
                Arguments.of("{\"born\": \"2021-02-29\"}", Condition.INVALID_OPERAND, "/filter/born"),
                Arguments.of("{\"born\": {\"$between\": [\"2020-01-01\", \"2020-13-01\"]}}", Condition.INVALID_OPERAND, "/filter/born/$between/1"),
                Arguments.of("{\"vaccinations\": {\"$some\": {\"administeredAt\": {\"$gt\": \"2024-01-01\"}}}}", Condition.INVALID_OPERAND,
                        "/filter/vaccinations/$some/administeredAt/$gt"),
                Arguments.of("{\"tags\": \"calm\"}", Condition.INVALID_OPERAND, "/filter/tags"),
                Arguments.of("{\"tags\": {\"$hasAll\": [1]}}", Condition.INVALID_OPERAND, "/filter/tags/$hasAll/0"),
                Arguments.of("{\"tags\": {\"$size\": \"2\"}}", Condition.INVALID_OPERAND, "/filter/tags/$size"),
                Arguments.of("{\"shelter\": \"North\"}", Condition.INVALID_OPERAND, "/filter/shelter"),
                // What a typed attribute does not implement.
                Arguments.of("{\"tags\": {\"$eq\": [\"calm\", \"indoor\"]}}", Condition.UNSUPPORTED_OPERATOR, "/filter/tags/$eq"),
                Arguments.of("{\"shelter\": {\"$eq\": {\"name\": \"North\", \"city\": \"Athens\"}}}", Condition.UNSUPPORTED_OPERATOR, "/filter/shelter/$eq"),
                Arguments.of("{\"born\": {\"$startsWith\": \"2020\"}}", Condition.UNSUPPORTED_OPERATOR, "/filter/born/$startsWith"),
                Arguments.of("{\"vaccinations\": {\"$some\": {\"$eq\": {\"vaccine\": \"rabies\"}}}}", Condition.UNSUPPORTED_OPERATOR,
                        "/filter/vaccinations/$some/$eq"),
                // §4.2: a column whose NULL could be absent or null declines $exists.
                Arguments.of("{\"microchip\": {\"$exists\": true}}", Condition.UNSUPPORTED_OPERATOR, "/filter/microchip/$exists"),
                Arguments.of("{\"shelter\": {\"$exists\": false}}", Condition.UNSUPPORTED_OPERATOR, "/filter/shelter/$exists"),
                Arguments.of("{\"vaccinations\": {\"$some\": {\"boosterDue\": {\"$exists\": false}}}}", Condition.UNSUPPORTED_OPERATOR,
                        "/filter/vaccinations/$some/boosterDue/$exists"),
                // The allowlist. Inside a quantifier, exposing the array exposes its elements' members (§3.5), but not
                // one they cannot hold, nor an association out of an element (pet, back to the record).
                Arguments.of("{\"id\": \"t1\"}", Condition.UNKNOWN_FIELD, "/filter/id"),
                Arguments.of("{\"owner.id\": \"o1\"}", Condition.UNKNOWN_FIELD, "/filter/owner.id"),
                Arguments.of("{\"vaccinations\": {\"$some\": {\"pet.name\": \"Ada\"}}}", Condition.UNKNOWN_FIELD, "/filter/vaccinations/$some/pet.name"),
                Arguments.of("{\"vaccinations\": {\"$some\": {\"vaccinations.vaccine\": \"rabies\"}}}", Condition.UNKNOWN_FIELD,
                        "/filter/vaccinations/$some/vaccinations.vaccine"),
                Arguments.of("{\"shelter.zip\": \"1\"}", Condition.UNKNOWN_FIELD, "/filter/shelter.zip"),
                // A position in a collection without an @OrderColumn is not stored.
                Arguments.of("{\"tags[0]\": \"calm\"}", Condition.UNKNOWN_FIELD, "/filter/tags[0]"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejections")
    void rejections(String filter, Condition condition, String pointer) {
        Problem problem = problem(filter);
        assertEquals(condition, problem.condition(), problem.detail());
        assertEquals(pointer, problem.pointer());
    }

    /** An enum's names compare by code point: U+FB00 is before U+1D538, though not by UTF-16 unit. */
    @Test
    void anEnumOrdersByCodePoint() {
        Postgres.transaction(em -> {
            em.persist(new Glyph("g1", Glyph.Letter.\uFB00));
            em.persist(new Glyph("g2", Glyph.Letter.\uD835\uDD38));
        });
        JpaBinding<Glyph> glyphs = JpaBinding.builder(Glyph.class).field("letter").build();
        assertEquals(List.of("g1"), Postgres.ids(Glyph.class,
                OpenPredicateSpecifications.compile(Spec.parse("{\"letter\": {\"$lt\": \"\uD835\uDD38\"}}"), glyphs), null));
        assertEquals(List.of("g2"), Postgres.ids(Glyph.class,
                OpenPredicateSpecifications.compile(Spec.parse("{\"letter\": {\"$gt\": \"\uFB00\"}}"), glyphs), null));
    }

    @Test
    void anEnumRejectionSaysWhatItAccepts() {
        assertEquals(List.of("AVAILABLE", "PENDING", "SOLD"), problem("{\"status\": \"Available\"}").extra().get("accepted"));
    }

    @Test
    void theBindingIsCheckedWhenItIsBuilt() {
        for (Runnable bad : List.<Runnable>of(
                () -> JpaBinding.builder(Pet.class).field("colour").build(),
                () -> JpaBinding.builder(Pet.class).field("name.first").build(),
                () -> JpaBinding.builder(Pet.class).field("tags.x").build(),
                () -> JpaBinding.builder(Pet.class).field("name.*").build(),
                () -> JpaBinding.builder(Pet.class).field("shelter.zip").build(),
                () -> JpaBinding.builder(Pet.class).field("chip", "chipNumber").build(),
                () -> JpaBinding.builder(Pet.class).field("a..b").build(),
                () -> JpaBinding.builder(Pet.class).field("name").document("doc").build(),
                () -> JpaBinding.builder(Pet.class).build())) {
            assertThrows(IllegalArgumentException.class, bad::run);
        }
    }

    @Test
    void attributePathsAreForSorting() {
        assertEquals(Optional.of("name"), PETS.attributePath("name"));
        assertEquals(Optional.of("microchip"), PETS.attributePath("chip"));
        assertEquals(Optional.of("owner.name"), PETS.attributePath("owner.name"));
        assertTrue(PETS.attributePath("shelter.city").isEmpty()); // only through shelter.*
        assertTrue(PETS.attributePath("tags").isEmpty()); // a collection
        assertTrue(PETS.attributePath("vaccinations.vaccine").isEmpty()); // through one
        assertTrue(PETS.attributePath("colour").isEmpty());
        assertTrue(PETS.attributePath("a..b").isEmpty());
        assertEquals(Pet.class, PETS.entityType());
        assertTrue(PETS.fields().contains("shelter.*"));
        assertTrue(PETS.document().isEmpty());
    }

    @Test
    void aNegatedSpecificationIsNegatedOnce() {
        // Hibernate 7.4 turns not(not(a = b)) into a <> b; the compiler negates around it, and
        // what it returns can be negated again by the caller.
        Specification<Pet> ne = OpenPredicateSpecifications.compile(Spec.parse("{\"status\": {\"$ne\": \"SOLD\"}}"), PETS);
        assertEquals(List.of("t3"), Postgres.ids(Pet.class, Specification.not(ne), null).stream().filter(id -> id.startsWith("t")).toList());
        assertEquals(List.of("t3"), search("{\"$not\": {\"status\": {\"$ne\": \"SOLD\"}}}"));
        assertEquals(List.of("t3"), search("{\"status\": {\"$not\": {\"$not\": {\"$eq\": \"SOLD\"}}}}"));
    }
}

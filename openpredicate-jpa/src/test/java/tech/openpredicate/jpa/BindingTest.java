package tech.openpredicate.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tech.openpredicate.Condition;
import tech.openpredicate.Problem;

/**
 * What a binding exposes and declines, checked by compiling filters, which needs no database: an
 * exposed array exposes its elements' members (§3.5), an excluded member keeps the array it is in
 * from the operators that would compare it, a column that cannot tell absent from null declines
 * {@code $exists} (§2.1, §4.2), and every {@code unsupported-operator} says what is accepted
 * where the clause was written (§8).
 */
class BindingTest {

    /** Only the array is bound: none of its elements' members is listed. */
    static final JpaBinding<Pet> ARRAY = JpaBinding.builder(Pet.class).fields("name", "vaccinations", "tags").build();

    static final JpaBinding<DocRecord> DOCUMENT = JpaBinding.builder(DocRecord.class).fields("name", "items").document("doc").build();

    static final JpaBinding<DocRecord> PRIVATE = JpaBinding.builder(DocRecord.class)
            .fields("name", "items", "meta.*").exclude("items.cost", "meta.secret").document("doc").build();

    static void compiles(String filter, JpaBinding<?> binding) {
        OpenPredicateSpecifications.compile(Spec.parse(filter), binding);
    }

    static Problem problem(String filter, JpaBinding<?> binding) {
        return assertThrows(Problem.class, () -> OpenPredicateSpecifications.compile(Spec.parse(filter), binding), filter);
    }

    static Problem problem(String filter, JpaBinding<?> binding, Condition condition, String pointer) {
        Problem problem = problem(filter, binding);
        assertEquals(condition, problem.condition(), problem.detail());
        assertEquals(pointer, problem.pointer());
        return problem;
    }

    @SuppressWarnings("unchecked")
    static List<String> accepted(Problem problem) {
        return (List<String>) problem.extra().get("acceptedOperators");
    }

    // -- §3.5: exposing an array exposes its elements -----------------------------------------------

    @Test
    void anExposedArrayExposesItsElementsMembers() {
        compiles("{\"vaccinations\": {\"$some\": {\"vaccine\": \"rabies\"}}}", ARRAY);
        compiles("{\"vaccinations\": {\"$every\": {\"$or\": [{\"boosterDue\": {\"$gte\": \"2025-01-01\"}}, {\"$not\": {\"vaccine\": \"parvo\"}}]}}}", ARRAY);
        compiles("{\"$not\": {\"vaccinations\": {\"$some\": {\"administeredAt\": {\"$lt\": \"2024-01-01T00:00:00Z\"}}}}}", ARRAY);
        // In a document, at every depth of nested quantifiers.
        compiles("{\"items\": {\"$some\": {\"sku\": \"A1\", \"qty\": {\"$gt\": 2}}}}", DOCUMENT);
        compiles("{\"items\": {\"$some\": {\"parts\": {\"$every\": {\"serial.prefix\": \"X\"}}}}}", DOCUMENT);
        // Outside a quantifier, a member of an element is still a path of its own.
        problem("{\"items.sku\": \"A1\"}", DOCUMENT, Condition.UNKNOWN_FIELD, "/filter/items.sku");
        problem("{\"items[0].sku\": \"A1\"}", DOCUMENT, Condition.UNKNOWN_FIELD, "/filter/items[0].sku");
    }

    @Test
    void aMemberTheElementsCannotHoldIsUnknown() {
        Problem p = problem("{\"vaccinations\": {\"$some\": {\"brand\": \"x\"}}}", ARRAY, Condition.UNKNOWN_FIELD,
                "/filter/vaccinations/$some/brand");
        // §8: the members the elements hold, as they are written inside the quantifier.
        assertEquals(List.of("administeredAt", "boosterDue", "id", "vaccine"), p.extra().get("queryableFields"));
        problem("{\"vaccinations\": {\"$some\": {\"vaccine.name\": \"x\"}}}", ARRAY, Condition.UNKNOWN_FIELD,
                "/filter/vaccinations/$some/vaccine.name");
    }

    @Test
    void anAssociationOutOfAnElementIsNotOneOfItsMembers() {
        // Vaccination.pet leads back to the record, and from there anywhere: it needs its own entry.
        Problem p = problem("{\"vaccinations\": {\"$some\": {\"pet.name\": \"Ada\"}}}", ARRAY, Condition.UNKNOWN_FIELD,
                "/filter/vaccinations/$some/pet.name");
        assertFalse(((List<?>) p.extra().get("queryableFields")).contains("pet"));
        compiles("{\"vaccinations\": {\"$some\": {\"pet.name\": \"Ada\"}}}",
                JpaBinding.builder(Pet.class).fields("vaccinations", "vaccinations.pet.name").build());
    }

    @Test
    void anAbsenceMayBeDeclaredOnAMemberOfAnExposedArray() {
        JpaBinding<Pet> pets = JpaBinding.builder(Pet.class).fields("vaccinations").absentWhenNull("vaccinations.boosterDue").build();
        compiles("{\"vaccinations\": {\"$some\": {\"boosterDue\": {\"$exists\": false}}}}", pets);
        assertThrows(IllegalArgumentException.class,
                () -> JpaBinding.builder(Pet.class).fields("name").absentWhenNull("vaccinations.boosterDue").build());
    }

    // -- §3.5: a private member -------------------------------------------------------------------

    static Stream<String> revealing() {
        return Stream.of("{\"$some\": {\"sku\": \"A1\"}}", "{\"$every\": {\"sku\": \"A1\"}}", "{\"$hasAll\": [{\"sku\": \"A1\"}]}",
                "{\"$eq\": []}", "{\"$ne\": []}", "{\"$in\": [[]]}", "{\"$nin\": [[]]}");
    }

    @ParameterizedTest
    @MethodSource("revealing")
    void anArrayHoldingAPrivateMemberDeclinesWhatWouldCompareIt(String constraint) {
        String op = constraint.substring(2, constraint.indexOf('"', 2));
        Problem p = problem("{\"items\": " + constraint + "}", PRIVATE, Condition.UNSUPPORTED_OPERATOR, "/filter/items/" + op);
        assertFalse(accepted(p).contains(op));
        assertTrue(accepted(p).containsAll(List.of("$size", "$exists", "$isNull")), accepted(p).toString());
        // Through a field-level $not, too.
        problem("{\"items\": {\"$not\": " + constraint + "}}", PRIVATE, Condition.UNSUPPORTED_OPERATOR, "/filter/items/$not/" + op);
    }

    @Test
    void anArrayHoldingAPrivateMemberKeepsWhatRevealsNothing() {
        compiles("{\"items\": {\"$size\": {\"$gte\": 1}}}", PRIVATE);
        compiles("{\"items\": {\"$size\": 2, \"$exists\": true}}", PRIVATE);
        compiles("{\"items\": {\"$isNull\": false}}", PRIVATE);
        // The shorthand is $eq (§4.7).
        problem("{\"items\": [{\"sku\": \"A1\"}]}", PRIVATE, Condition.UNSUPPORTED_OPERATOR, "/filter/items");
        // An object holding one, exposed through .*, likewise; the member itself is unknown.
        problem("{\"meta\": {\"$eq\": {\"a\": 1}}}", PRIVATE, Condition.UNSUPPORTED_OPERATOR, "/filter/meta/$eq");
        problem("{\"meta.secret\": 1}", PRIVATE, Condition.UNKNOWN_FIELD, "/filter/meta.secret");
        compiles("{\"meta.a\": 1}", PRIVATE);
        assertEquals(List.of("meta.*", "items", "name").stream().sorted().toList(),
                problem("{\"meta.secret.x\": 1}", PRIVATE).extra().get("queryableFields"));
    }

    @Test
    void aPrivateMemberIsUnknownInsideAQuantifier() {
        JpaBinding<Pet> pets = JpaBinding.builder(Pet.class).fields("vaccinations").exclude("vaccinations.boosterDue").build();
        assertEquals(JpaBinding.REVEALING, pets.declinedOperators("vaccinations"));
        problem("{\"vaccinations\": {\"$some\": {\"vaccine\": \"rabies\"}}}", pets, Condition.UNSUPPORTED_OPERATOR, "/filter/vaccinations/$some");
        compiles("{\"vaccinations\": {\"$size\": 2}}", pets);
        // A private member one level further in: the array holding the object holding it declines too.
        JpaBinding<DocRecord> nested = JpaBinding.builder(DocRecord.class).fields("items").exclude("items.supplier.cost").document("doc").build();
        problem("{\"items\": {\"$some\": {\"sku\": \"A1\"}}}", nested, Condition.UNSUPPORTED_OPERATOR, "/filter/items/$some");
        // Without exclusions, nothing is declined.
        assertEquals(Set.of(), DOCUMENT.declinedOperators("items"));
    }

    @Test
    void anExclusionIsCheckedWhenTheBindingIsBuilt() {
        for (Runnable bad : List.<Runnable>of(
                () -> JpaBinding.builder(Pet.class).fields("vaccinations").exclude("vaccinations.boostrDue").build(), // misspelled
                () -> JpaBinding.builder(Pet.class).fields("vaccinations").exclude("vaccinations[0].boosterDue").build(),
                () -> JpaBinding.builder(Pet.class).fields("name").exclude("name").build(),
                () -> JpaBinding.builder(Pet.class).fields("vaccinations", "vaccinations.vaccine").exclude("vaccinations.vaccine").build(),
                () -> JpaBinding.builder(Pet.class).fields("name").exclude("colour").build())) {
            assertThrows(IllegalArgumentException.class, bad::run);
        }
    }

    // -- §2.1, §4.2: $exists where NULL could be either -----------------------------------------------

    static final JpaBinding<Pet> PETS = TypedTest.PETS;

    @Test
    void aColumnThatCannotTellAbsentFromNullDeclinesExists() {
        for (String path : List.of("microchip", "chip", "shelter", "shelter.city", "owner.name")) {
            Problem p = problem("{\"" + path + "\": {\"$exists\": true}}", PETS, Condition.UNSUPPORTED_OPERATOR, "/filter/" + path + "/$exists");
            assertFalse(accepted(p).contains("$exists"));
            assertTrue(accepted(p).contains("$isNull"));
            assertEquals(Set.of("$exists"), PETS.declinedOperators(path));
        }
        problem("{\"$or\": [{\"name\": \"Ada\"}, {\"microchip\": {\"$not\": {\"$exists\": false}}}]}", PETS,
                Condition.UNSUPPORTED_OPERATOR, "/filter/$or/1/microchip/$not/$exists");
        problem("{\"vaccinations\": {\"$some\": {\"vaccine\": {\"$exists\": true}}}}", PETS, Condition.UNSUPPORTED_OPERATOR,
                "/filter/vaccinations/$some/vaccine/$exists");
        // $isNull is answered: NULL is null.
        compiles("{\"microchip\": {\"$isNull\": true}}", PETS);
    }

    @Test
    void existsIsAnsweredWhereTheBindingSaysWhatNullIs() {
        JpaBinding<Pet> pets = JpaBinding.builder(Pet.class).fields("microchip", "shelter.*", "owner.name", "tags", "vaccinations")
                .absentWhenNull("microchip", "shelter", "shelter.city", "vaccinations.boosterDue").build();
        for (String filter : List.of("{\"microchip\": {\"$exists\": true}}", "{\"shelter\": {\"$exists\": false}}",
                "{\"shelter.city\": {\"$exists\": true}}", "{\"vaccinations\": {\"$every\": {\"boosterDue\": {\"$exists\": true}}}}")) {
            compiles(filter, pets);
        }
        assertEquals(Set.of(), pets.declinedOperators("shelter"));
        assertEquals(Set.of("$exists"), pets.declinedOperators("owner.name"));
        compiles("{\"microchip\": {\"$exists\": true}}", TypedTest.FLAGGED);
        // A collection is always there, and so is an element of one.
        compiles("{\"tags\": {\"$exists\": true}}", PETS);
        compiles("{\"tags\": {\"$some\": {\"$exists\": true}}}", PETS);
        compiles("{\"vaccinations\": {\"$some\": {\"$exists\": true}}}", PETS);
        // A position is there or not; a member at it is a column like any other.
        JpaBinding<TypedRecord> records = JpaBinding.builder(TypedRecord.class).fields("tags", "vaccinations", "vaccinations.vaccine").build();
        compiles("{\"tags[2]\": {\"$exists\": true}}", records);
        compiles("{\"vaccinations[1]\": {\"$exists\": false}}", records);
        problem("{\"vaccinations[0].vaccine\": {\"$exists\": true}}", records, Condition.UNSUPPORTED_OPERATOR,
                "/filter/vaccinations[0].vaccine/$exists");
        // A document keeps the two apart.
        compiles("{\"name\": {\"$exists\": false}}", DOCUMENT);
        assertEquals(Set.of(), DOCUMENT.declinedOperators("name"));
    }

    // -- §8: acceptedOperators --------------------------------------------------------------------

    @Test
    void anOperatorOutsideTheProfilesSaysWhatIsAccepted() {
        Options core = Options.builder().profiles(Set.of("core")).build();
        Problem p = assertThrows(Problem.class,
                () -> OpenPredicateSpecifications.compile(Spec.parse("{\"name\": {\"$like\": \"a%\"}}"), DOCUMENT, core));
        assertEquals(Condition.UNSUPPORTED_OPERATOR, p.condition());
        assertEquals(List.of("$eq", "$ne", "$in", "$nin", "$gt", "$gte", "$lt", "$lte", "$exists", "$isNull", "$not", "$unknownAs"), accepted(p));
        // On a typed column that declines $exists, it is left out.
        p = assertThrows(Problem.class,
                () -> OpenPredicateSpecifications.compile(Spec.parse("{\"items\": {\"$some\": {\"$eq\": 1}}}"), DOCUMENT, core));
        assertEquals("/filter/items/$some", p.pointer());
        assertFalse(accepted(p).contains("$some"));
        p = assertThrows(Problem.class,
                () -> OpenPredicateSpecifications.compile(Spec.parse("{\"microchip\": {\"$contains\": \"1\"}}"), PETS, core));
        assertFalse(accepted(p).contains("$exists"));
    }

    @Test
    void aStringOperatorOnADateSaysWhatIsAccepted() {
        Problem p = problem("{\"born\": {\"$startsWith\": \"2020\"}}", PETS, Condition.UNSUPPORTED_OPERATOR, "/filter/born/$startsWith");
        assertTrue(accepted(p).contains("$gt"));
        assertFalse(accepted(p).contains("$like"));
        assertFalse(accepted(p).contains("$startsWith"));
    }
}

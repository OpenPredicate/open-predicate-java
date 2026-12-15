package tech.openpredicate.spring.boot;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tech.openpredicate.Condition;
import tech.openpredicate.StrictJson;
import tech.openpredicate.spring.boot.app.Pet;

/** What the auto-configuration builds from configuration, without a database. */
class AutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(OpenPredicateAutoConfiguration.class));

    @Test
    void buildsResourcesFromConfiguration() {
        runner.withPropertyValues(
                        "openpredicate.resources.pets.entity=" + Pet.class.getName(),
                        "openpredicate.resources.pets.fields=name,status",
                        "openpredicate.resources.pets.attributes.[city]=shelter.city",
                        "openpredicate.resources.pets.max-depth=3")
                .run(context -> {
                    SearchResource<?> pets = context.getBean(SearchResources.class).byName("pets").orElseThrow();
                    assertThat(pets.entityType()).isEqualTo(Pet.class);
                    assertThat(pets.binding().fields()).contains("name", "status", "city");
                    assertThat(pets.binding().attributePath("city")).contains("shelter.city");
                    assertThat(pets.endpoint()).isEmpty();
                    assertThat(pets.responseFields()).isEqualTo(List.of("id", "name", "status", "city"));
                });
    }

    @Test
    void generatesTheFilterSchemaFromTheResourceSchema() {
        String schema = SearchEndpointTest.specRoot().resolve("examples/pet.schema.json").toUri().toString();
        runner.withPropertyValues(
                        "openpredicate.resources.pets.entity=" + Pet.class.getName(),
                        "openpredicate.resources.pets.fields=name,status",
                        "openpredicate.resources.pets.resource-schema=" + schema)
                .run(context -> {
                    SearchResource<?> pets = context.getBean(SearchResources.class).byName("pets").orElseThrow();
                    assertThat(pets.filterSchema()).isPresent();
                    assertThat(pets.capabilities().orElseThrow().get("profiles").toString()).contains("core");
                    assertThat(pets.warnings()).isEmpty();
                    // The generated schema is what the validator checks against.
                    assertThat(pets.validator().validate(StrictJson.parse("{\"name\": {\"$regex\": \"^A\"}}")).orElseThrow().condition())
                            .isEqualTo(Condition.UNSUPPORTED_OPERATOR);
                    assertThat(pets.validator().validate(StrictJson.parse("{\"internalNotes\": \"x\"}")).orElseThrow().condition())
                            .isEqualTo(Condition.UNKNOWN_FIELD);
                });
    }

    private static String petSchema() {
        return SearchEndpointTest.specRoot().resolve("examples/pet.schema.json").toUri().toString();
    }

    private static List<String> strings(tools.jackson.databind.JsonNode array) {
        List<String> out = new java.util.ArrayList<>();
        array.forEach(n -> out.add(n.asString()));
        return out;
    }

    /** §2.1, §4.2: a column that cannot tell absent from null declines $exists, and the documents say so. */
    @Test
    void aProfileIsListedOnlyWhereTheBindingImplementsItInFull() {
        runner.withPropertyValues(
                        "openpredicate.resources.pets.entity=" + Pet.class.getName(),
                        "openpredicate.resources.pets.fields=name,status,species,born",
                        "openpredicate.resources.pets.absent-when-null=born",
                        "openpredicate.resources.pets.resource-schema=" + petSchema())
                .run(context -> {
                    SearchResource<?> pets = context.getBean(SearchResources.class).byName("pets").orElseThrow();
                    tools.jackson.databind.JsonNode capabilities = pets.capabilities().orElseThrow();
                    assertThat(strings(capabilities.get("profiles"))).doesNotContain("core").contains("strings", "ranges", "collections");
                    assertThat(strings(capabilities.at("/fields/species/operators"))).doesNotContain("$exists").contains("$eq", "$unknownAs");
                    assertThat(strings(capabilities.at("/fields/born/operators"))).contains("$exists");
                    // Not exposed, so not the binding's to decline: the compiler answers unknown-field.
                    assertThat(strings(capabilities.at("/fields/weightKg/operators"))).contains("$exists");
                    assertThat(pets.filterSchema().orElseThrow().at("/$defs/C_species/properties").has("$exists")).isFalse();
                    assertThat(pets.filterSchema().orElseThrow().at("/$defs/C_born/properties").has("$exists")).isTrue();
                    // The validator rejects it before the compiler would, saying what is accepted there (§8).
                    tech.openpredicate.Problem problem = pets.validator()
                            .validate(StrictJson.parse("{\"species\": {\"$exists\": true}}")).orElseThrow();
                    assertThat(problem.condition()).isEqualTo(Condition.UNSUPPORTED_OPERATOR);
                    assertThat(problem.pointer()).isEqualTo("/filter/species/$exists");
                    assertThat(problem.detail()).doesNotContain("core");
                    assertThat(strings(StrictJson.MAPPER.valueToTree(problem.extra().get("acceptedOperators"))))
                            .isEqualTo(strings(capabilities.at("/fields/species/operators")));
                });
        runner.withPropertyValues(
                        "openpredicate.resources.pets.entity=" + Pet.class.getName(),
                        "openpredicate.resources.pets.fields=name,status,species,born",
                        "openpredicate.resources.pets.absent-when-null=species,born",
                        "openpredicate.resources.pets.resource-schema=" + petSchema())
                .run(context -> assertThat(strings(context.getBean(SearchResources.class).byName("pets").orElseThrow()
                        .capabilities().orElseThrow().get("profiles"))).contains("core"));
    }

    /** §3.5: an excluded member keeps the array it is in from what would compare it. */
    @Test
    void anExcludedMemberIsDeclaredInConfiguration() {
        runner.withPropertyValues(
                        "openpredicate.resources.pets.entity=" + Pet.class.getName(),
                        "openpredicate.resources.pets.fields=name,status,vaccinations",
                        "openpredicate.resources.pets.exclude=vaccinations.boosterDue",
                        "openpredicate.resources.pets.resource-schema=" + petSchema())
                .run(context -> {
                    SearchResource<?> pets = context.getBean(SearchResources.class).byName("pets").orElseThrow();
                    assertThat(pets.binding().excluded()).containsExactly("vaccinations.boosterDue");
                    tools.jackson.databind.JsonNode capabilities = pets.capabilities().orElseThrow();
                    assertThat(strings(capabilities.at("/fields/vaccinations/operators")))
                            .doesNotContain("$some", "$every", "$eq", "$ne").contains("$size", "$exists");
                    assertThat(strings(capabilities.get("profiles"))).doesNotContain("collections", "core");
                    assertThat(pets.validator().validate(StrictJson.parse("{\"vaccinations\": {\"$some\": {\"vaccine\": \"rabies\"}}}"))
                            .orElseThrow().condition()).isEqualTo(Condition.UNSUPPORTED_OPERATOR);
                });
    }

    @Test
    void anEndpointIsOptIn() {
        runner.withPropertyValues("openpredicate.resources.pets.entity=" + Pet.class.getName(), "openpredicate.resources.pets.fields=name")
                .run(context -> assertThat(context.getBean(SearchResources.class).byName("pets").orElseThrow().endpoint()).isEmpty());
    }

    @Test
    void aResourceNeedsAnEntity() {
        runner.withPropertyValues("openpredicate.resources.pets.fields=name")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().rootCause().hasMessageContaining("openpredicate.resources.pets.entity is required"));
    }

    @Test
    void declaredBeansJoinConfiguredOnes() {
        runner.withPropertyValues("openpredicate.resources.pets.entity=" + Pet.class.getName(), "openpredicate.resources.pets.fields=name")
                .withBean("adoptable", SearchResource.class, () -> SearchResource.builder("adoptable", Pet.class)
                        .binding(b -> b.field("status")).build())
                .run(context -> {
                    SearchResources resources = context.getBean(SearchResources.class);
                    assertThat(resources.all()).extracting(SearchResource::name).containsExactlyInAnyOrder("pets", "adoptable");
                });
    }
}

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

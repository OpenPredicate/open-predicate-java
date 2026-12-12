package tech.openpredicate.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tech.openpredicate.Condition;
import tech.openpredicate.Problem;

/**
 * The specification in a Spring Data repository: {@code findAll(spec, pageable)} pages and sorts
 * what the filter selects, the count query runs the same filter, and the filter composes with
 * other specifications. Against its own database in the shared PostgreSQL container.
 */
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class SpringDataTest {

    static final JpaBinding<Pet> PETS = JpaBinding.builder(Pet.class)
            .fields("name", "status", "born", "tags", "shelter.*", "vaccinations", "vaccinations.vaccine", "vaccinations.boosterDue")
            .build();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws SQLException {
        Postgres.CONTAINER.start();
        try (Connection c = DriverManager.getConnection(Postgres.CONTAINER.getJdbcUrl(), Postgres.CONTAINER.getUsername(),
                Postgres.CONTAINER.getPassword()); Statement s = c.createStatement()) {
            if (!s.executeQuery("select 1 from pg_database where datname = 'spring'").next()) {
                s.execute("create database spring");
            }
        }
        String url = Postgres.CONTAINER.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/spring$1");
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", Postgres.CONTAINER::getUsername);
        registry.add("spring.datasource.password", Postgres.CONTAINER::getPassword);
    }

    @Autowired
    PetRepository pets;

    @BeforeEach
    void load() {
        String[][] rows = {
                {"s1", "Ada", "AVAILABLE", "2020-03-01", "Athens"},
                {"s2", "bruno", "AVAILABLE", "2018-07-15", "Patras"},
                {"s3", "Cleo", "PENDING", "2022-11-05", "Athens"},
                {"s4", "Dash", "SOLD", "2019-01-20", "Volos"},
                {"s5", "Echo", "AVAILABLE", "2021-06-30", "Athens"},
                {"s6", "Fig", "AVAILABLE", null, "Athens"},
        };
        for (String[] row : rows) {
            Pet pet = new Pet(row[0], row[1], Pet.Status.valueOf(row[2]));
            pet.born = row[3] == null ? null : LocalDate.parse(row[3]);
            pet.shelter = new Pet.Shelter(row[4] + " Shelter", row[4]);
            pet.tags.add(row[0].equals("s2") ? "loud" : "calm");
            if (!row[0].equals("s6")) {
                pet.vaccinated("rabies", "2024-01-10T09:00:00Z", row[0].equals("s1") ? "2025-01-10" : "2026-01-10");
            }
            pets.save(pet);
        }
        pets.flush();
    }

    static Specification<Pet> spec(String filter) {
        return OpenPredicateSpecifications.compile(Spec.parse(filter), PETS);
    }

    static List<String> ids(Iterable<Pet> found) {
        List<String> ids = new java.util.ArrayList<>();
        found.forEach(p -> ids.add(p.getId()));
        return ids;
    }

    @Test
    void pagingAndSortingComposeWithTheFilter() {
        Specification<Pet> athens = spec("{\"status\": \"AVAILABLE\", \"shelter.city\": \"Athens\"}");
        Page<Pet> first = pets.findAll(athens, PageRequest.of(0, 2, Sort.by("name")));
        assertEquals(3, first.getTotalElements()); // the count query runs the filter too
        assertEquals(2, first.getTotalPages());
        assertEquals(List.of("s1", "s5"), ids(first)); // Ada, Echo
        assertEquals(List.of("s6"), ids(pets.findAll(athens, PageRequest.of(1, 2, Sort.by("name")))));
        assertEquals(List.of("s6", "s5", "s1"), ids(pets.findAll(athens, Sort.by(Sort.Direction.DESC, "name"))));
    }

    @Test
    void aQuantifierDoesNotMultiplyRows() {
        Specification<Pet> vaccinated = spec("{\"vaccinations\": {\"$some\": {\"vaccine\": \"rabies\"}}, \"tags\": {\"$some\": {\"$ne\": \"x\"}}}");
        Page<Pet> page = pets.findAll(vaccinated, PageRequest.of(0, 10, Sort.by("born").descending()));
        assertEquals(5, page.getTotalElements());
        assertEquals(List.of("s3", "s5", "s1", "s4", "s2"), ids(page));
        // §5.8: s6 has no vaccinations, so $every is vacuously TRUE for it; s1's booster is before 2026.
        assertEquals(List.of("s2", "s3", "s4", "s5", "s6"),
                ids(pets.findAll(spec("{\"vaccinations\": {\"$every\": {\"boosterDue\": {\"$gte\": \"2026-01-01\"}}}}"), Sort.by("id"))));
    }

    @Test
    void theFilterComposesWithOtherSpecifications() {
        Specification<Pet> available = spec("{\"status\": \"AVAILABLE\"}");
        Specification<Pet> born = spec("{\"born\": {\"$lt\": \"2021-01-01\"}}");
        assertEquals(List.of("s1", "s2"), ids(pets.findAll(available.and(born), Sort.by("id"))));
        // Specification.not of a three-valued filter: s6's born is NULL, UNKNOWN either way.
        assertEquals(List.of("s3", "s5"), ids(pets.findAll(Specification.not(born), Sort.by("id"))));
        assertEquals(List.of("s3", "s4"), ids(pets.findAll(Specification.not(available), Sort.by("id"))));
        assertEquals(4, pets.count(available));
    }

    @Test
    void aProblemComesFromCompileNotFromTheRepository() {
        Problem problem = assertThrows(Problem.class, () -> spec("{\"microchip\": \"X\"}"));
        assertEquals(Condition.UNKNOWN_FIELD, problem.condition());
        assertEquals(Condition.INVALID_OPERAND, assertThrows(Problem.class, () -> spec("{\"status\": \"available\"}")).condition());
    }
}

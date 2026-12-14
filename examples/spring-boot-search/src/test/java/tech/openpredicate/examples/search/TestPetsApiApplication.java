package tech.openpredicate.examples.search;

import org.springframework.boot.SpringApplication;

/** The API against PostgreSQL in Docker: {@code ./mvnw -pl examples/spring-boot-search spring-boot:test-run}. */
public class TestPetsApiApplication {

    public static void main(String[] args) {
        SpringApplication.from(PetsApiApplication::main).with(PostgresContainer.class).run(args);
    }
}

package tech.openpredicate.examples.mcp;

import org.springframework.boot.SpringApplication;

/** The server against PostgreSQL in Docker: {@code ./mvnw -pl examples/spring-ai-mcp spring-boot:test-run}. */
public class TestPetSearchApplication {

    public static void main(String[] args) {
        SpringApplication.from(PetSearchApplication::main).with(PostgresContainer.class).run(args);
    }
}

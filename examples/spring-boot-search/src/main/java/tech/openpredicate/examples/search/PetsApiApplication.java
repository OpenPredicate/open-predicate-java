package tech.openpredicate.examples.search;

import java.io.InputStream;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import tech.openpredicate.StrictJson;
import tools.jackson.databind.JsonNode;

/**
 * A search API over the specification's example pets. The search resource, its endpoint, its
 * capability document and its filter schema are declared in application.yaml; the only code is
 * the entity, the repository, {@link PetStatsController} and the seed data.
 */
@SpringBootApplication
public class PetsApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(PetsApiApplication.class, args);
    }

    /** The eight pets of the specification's examples/mcp-server/pets.mjs. */
    @Bean
    ApplicationRunner seed(PetRepository pets) {
        return args -> {
            if (pets.count() > 0) {
                return;
            }
            JsonNode records;
            try (InputStream in = PetsApiApplication.class.getResourceAsStream("/pets.json")) {
                records = StrictJson.parse(in.readAllBytes());
            }
            for (JsonNode r : records) {
                Pet pet = new Pet();
                pet.setId(r.get("id").asString());
                pet.setName(r.get("name").asString());
                pet.setSpecies(r.get("species").asString());
                pet.setStatus(r.get("status").asString());
                pet.setBorn(LocalDate.parse(r.get("born").asString()));
                pet.setWeightKg(r.get("weightKg").asDouble());
                pet.setNeutered(r.get("neutered").asBoolean());
                pet.setMicrochip(r.hasNonNull("microchip") ? r.get("microchip").asString() : null);
                pet.setMicrochipRecorded(r.has("microchip"));
                List<String> tags = new ArrayList<>();
                r.get("tags").forEach(t -> tags.add(t.asString()));
                pet.setTags(tags);
                JsonNode s = r.get("shelter");
                Shelter shelter = new Shelter();
                shelter.setName(s.get("name").asString());
                shelter.setCity(s.get("city").asString());
                shelter.setCapacity(s.get("capacity").asInt());
                pet.setShelter(shelter);
                List<Vaccination> vaccinations = new ArrayList<>();
                for (JsonNode v : r.get("vaccinations")) {
                    Vaccination vaccination = new Vaccination();
                    vaccination.setVaccine(v.get("vaccine").asString());
                    if (v.hasNonNull("administeredAt")) {
                        vaccination.setAdministeredAt(OffsetDateTime.parse(v.get("administeredAt").asString()));
                    }
                    if (v.hasNonNull("boosterDue")) {
                        vaccination.setBoosterDue(LocalDate.parse(v.get("boosterDue").asString()));
                    }
                    vaccinations.add(vaccination);
                }
                pet.setVaccinations(vaccinations);
                pet.setInternalNotes(r.path("internalNotes").asString(null));
                pets.save(pet);
            }
        };
    }
}

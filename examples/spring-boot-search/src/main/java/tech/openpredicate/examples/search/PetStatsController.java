package tech.openpredicate.examples.search;

import java.util.Map;
import java.util.TreeMap;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tech.openpredicate.spring.boot.OpenPredicateFilter;

/**
 * An endpoint of the application's own, with its own response shape, that takes the same filter
 * as the search endpoint. {@code @OpenPredicateFilter} reads {@code {"filter": …}} from the body,
 * parses it strictly, validates it against the resource's generated schema and limits, and
 * compiles it with the resource's binding. A rejected filter never reaches the method: it is a 400
 * {@code application/problem+json} naming the §8 condition, exactly as the search endpoint's.
 */
@RestController
public class PetStatsController {

    private final PetRepository pets;

    public PetStatsController(PetRepository pets) {
        this.pets = pets;
    }

    /** How many pets match, and how many of each species. */
    @PostMapping("/pets/stats")
    @Transactional(readOnly = true)
    public Stats stats(@OpenPredicateFilter("pets") Specification<Pet> filter) {
        Map<String, Long> bySpecies = new TreeMap<>();
        long count = 0;
        for (Pet pet : pets.findAll(filter)) {
            bySpecies.merge(pet.getSpecies(), 1L, Long::sum);
            count++;
        }
        return new Stats(count, bySpecies);
    }

    public record Stats(long count, Map<String, Long> bySpecies) {}
}

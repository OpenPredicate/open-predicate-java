package tech.openpredicate.spring.boot.app;

import java.util.List;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tech.openpredicate.spring.boot.OpenPredicateFilter;

/** An application's own endpoint, with its own response shape, using the argument resolver. */
@RestController
public class PetController {

    private final PetRepository pets;

    public PetController(PetRepository pets) {
        this.pets = pets;
    }

    @PostMapping("/custom/pet-names")
    @Transactional(readOnly = true)
    public List<String> names(@OpenPredicateFilter Specification<Pet> filter) {
        return pets.findAll(filter, Sort.by("name")).stream().map(Pet::getName).toList();
    }
}

package tech.openpredicate.examples.mcp;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface PetRepository extends JpaRepository<Pet, String>, JpaSpecificationExecutor<Pet> {}

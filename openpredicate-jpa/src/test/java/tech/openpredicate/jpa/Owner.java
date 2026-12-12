package tech.openpredicate.jpa;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "op_owner")
public class Owner {

    @Id
    String id;

    String name;

    protected Owner() {}

    Owner(String id, String name) {
        this.id = id;
        this.name = name;
    }
}

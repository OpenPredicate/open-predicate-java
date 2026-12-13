package tech.openpredicate.jpa;

import jakarta.persistence.CascadeType;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** A pet as an application would map it: an enum, a date, an embeddable, an association, two collections. */
@Entity
@Table(name = "op_pet")
public class Pet {

    public enum Status { AVAILABLE, PENDING, SOLD }

    @Embeddable
    public static class Shelter {
        @Column(name = "shelter_name")
        String name;

        @Column(name = "shelter_city")
        String city;

        protected Shelter() {}

        Shelter(String name, String city) {
            this.name = name;
            this.city = city;
        }
    }

    @Entity
    @Table(name = "op_pet_vaccination")
    public static class Vaccination {
        @Id
        @GeneratedValue
        Long id;

        String vaccine;
        Instant administeredAt;
        LocalDate boosterDue;

        @ManyToOne
        @JoinColumn(name = "pet_id")
        Pet pet;

        protected Vaccination() {}

        Vaccination(Pet pet, String vaccine, String administeredAt, String boosterDue) {
            this.pet = pet;
            this.vaccine = vaccine;
            this.administeredAt = Instant.parse(administeredAt);
            this.boosterDue = boosterDue == null ? null : LocalDate.parse(boosterDue);
        }
    }

    @Id
    String id;

    String name;
    String species;

    @Enumerated(EnumType.STRING)
    Status status;

    LocalDate born;
    BigDecimal weightKg;
    Integer age;
    String microchip;

    /** Read only by TypedTest's flagged binding, in which Ada's microchip is a stale value of a member she lacks. */
    Boolean microchipRecorded;

    @Embedded
    Shelter shelter;

    @ManyToOne
    Owner owner;

    @ElementCollection
    @CollectionTable(name = "op_pet_tags")
    @Column(name = "tag")
    Set<String> tags = new LinkedHashSet<>();

    @OneToMany(mappedBy = "pet", cascade = CascadeType.ALL, orphanRemoval = true)
    List<Vaccination> vaccinations = new ArrayList<>();

    protected Pet() {}

    Pet(String id, String name, Status status) {
        this.id = id;
        this.name = name;
        this.status = status;
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    Pet vaccinated(String vaccine, String administeredAt, String boosterDue) {
        vaccinations.add(new Vaccination(this, vaccine, administeredAt, boosterDue));
        return this;
    }
}

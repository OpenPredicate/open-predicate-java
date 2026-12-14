package tech.openpredicate.examples.search;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** The specification's example pet (examples/pet.schema.json), as a JPA entity. */
@Entity
public class Pet {

    @Id
    private String id;
    private String name;
    private String species;
    private String status;
    private LocalDate born;
    private Double weightKg;
    private Boolean neutered;
    private String microchip;

    /** Whether the record has a microchip member: null is "has none", absent is "not recorded". */
    private Boolean microchipRecorded;

    @ElementCollection
    @CollectionTable(name = "pet_tags")
    private List<String> tags = new ArrayList<>();

    @Embedded
    private Shelter shelter;

    @ElementCollection
    @CollectionTable(name = "pet_vaccinations")
    private List<Vaccination> vaccinations = new ArrayList<>();

    /** Not queryable, and not returned: pet.schema.json marks it x-open-predicate: false. */
    private String internalNotes;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getSpecies() { return species; }
    public void setSpecies(String species) { this.species = species; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDate getBorn() { return born; }
    public void setBorn(LocalDate born) { this.born = born; }
    public Double getWeightKg() { return weightKg; }
    public void setWeightKg(Double weightKg) { this.weightKg = weightKg; }
    public Boolean getNeutered() { return neutered; }
    public void setNeutered(Boolean neutered) { this.neutered = neutered; }
    public String getMicrochip() { return microchip; }
    public void setMicrochip(String microchip) { this.microchip = microchip; }
    public Boolean getMicrochipRecorded() { return microchipRecorded; }
    public void setMicrochipRecorded(Boolean microchipRecorded) { this.microchipRecorded = microchipRecorded; }
    public List<String> getTags() { return tags; }
    public void setTags(List<String> tags) { this.tags = tags; }
    public Shelter getShelter() { return shelter; }
    public void setShelter(Shelter shelter) { this.shelter = shelter; }
    public List<Vaccination> getVaccinations() { return vaccinations; }
    public void setVaccinations(List<Vaccination> vaccinations) { this.vaccinations = vaccinations; }
    public String getInternalNotes() { return internalNotes; }
    public void setInternalNotes(String internalNotes) { this.internalNotes = internalNotes; }
}

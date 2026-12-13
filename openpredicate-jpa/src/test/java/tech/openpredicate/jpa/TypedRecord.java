package tech.openpredicate.jpa;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * The conformance records as typed attributes, without a document. {@code notes} has no column:
 * across the records it is a string, a number, an array, an object, a boolean and null, which no
 * typed attribute can hold. {@code status} is an enum stored by ordinal, which the compiler
 * matches by name all the same. NULL is absent in the attributes some records lack; {@code
 * microchip}, null in two records and absent in a third, keeps them apart with a flag.
 */
@Entity
@Table(name = "op_typed_record")
public class TypedRecord {

    public enum Status { available, pending, sold }

    @Embeddable
    public static class Shelter {
        @Column(name = "shelter_name")
        String name;

        @Column(name = "shelter_city")
        String city;
        Integer capacity;
    }

    @Embeddable
    public static class Vaccination {
        String vaccine;
        OffsetDateTime administeredAt;
        LocalDate boosterDue;
    }

    @Id
    String id;

    String name;
    String species;
    Status status;
    LocalDate born;
    Double weightKg;
    Boolean neutered;
    String microchip;

    /** Whether the record has a microchip member, which is null in two records and absent in one. */
    Boolean microchipPresent;
    Integer priceCents;
    Long costCents;

    /** The record's {@code $rate}. */
    Integer rate;

    /** The record's {@code size.raw}. */
    String sizeRaw;

    @Embedded
    Shelter shelter;

    @ElementCollection
    @CollectionTable(name = "op_typed_record_tags")
    @OrderColumn(name = "position")
    @Column(name = "tag")
    List<String> tags = new ArrayList<>();

    @ElementCollection
    @CollectionTable(name = "op_typed_record_vaccinations")
    @OrderColumn(name = "position")
    List<Vaccination> vaccinations = new ArrayList<>();

    protected TypedRecord() {}

    TypedRecord(String id) {
        this.id = id;
    }
}

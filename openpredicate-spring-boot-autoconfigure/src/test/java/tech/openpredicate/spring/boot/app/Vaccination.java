package tech.openpredicate.spring.boot.app;

import jakarta.persistence.Embeddable;
import java.time.LocalDate;
import java.time.OffsetDateTime;

@Embeddable
public class Vaccination {

    private String vaccine;
    private OffsetDateTime administeredAt;
    private LocalDate boosterDue;

    public String getVaccine() { return vaccine; }
    public void setVaccine(String vaccine) { this.vaccine = vaccine; }
    public OffsetDateTime getAdministeredAt() { return administeredAt; }
    public void setAdministeredAt(OffsetDateTime administeredAt) { this.administeredAt = administeredAt; }
    public LocalDate getBoosterDue() { return boosterDue; }
    public void setBoosterDue(LocalDate boosterDue) { this.boosterDue = boosterDue; }
}

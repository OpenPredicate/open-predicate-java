package tech.openpredicate.examples.search;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

@Embeddable
public class Shelter {

    @Column(name = "shelter_name")
    private String name;
    private String city;
    private Integer capacity;

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getCity() { return city; }
    public void setCity(String city) { this.city = city; }
    public Integer getCapacity() { return capacity; }
    public void setCapacity(Integer capacity) { this.capacity = capacity; }
}

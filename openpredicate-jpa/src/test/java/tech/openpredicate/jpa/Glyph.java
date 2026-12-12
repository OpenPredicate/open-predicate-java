package tech.openpredicate.jpa;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** An enum whose constants' names are outside and inside the Basic Multilingual Plane. */
@Entity
@Table(name = "op_glyph")
public class Glyph {

    public enum Letter { \uFB00, \uD835\uDD38 }

    @Id
    String id;

    Letter letter;

    protected Glyph() {}

    Glyph(String id, Letter letter) {
        this.id = id;
        this.letter = letter;
    }
}

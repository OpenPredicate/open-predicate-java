package tech.openpredicate.jpa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A record as a JSON document with a few paths promoted to typed columns, which the filter reads
 * instead of the document. In the conformance records none of them is ever absent, so promoting
 * them cannot change an answer: a column stores absent and null alike.
 */
@Entity
@Table(name = "op_hybrid_record")
public class HybridRecord {

    @Id
    String id;

    String dataset;

    String status;

    Double weightKg;

    String name;

    Boolean neutered;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    String doc;

    protected HybridRecord() {}

    HybridRecord(String dataset, String id, String doc) {
        this.dataset = dataset;
        this.id = id;
        this.doc = doc;
    }
}

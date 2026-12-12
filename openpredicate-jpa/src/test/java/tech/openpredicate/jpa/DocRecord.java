package tech.openpredicate.jpa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** A record as a JSON document: every path is read from {@code doc}. */
@Entity
@Table(name = "op_doc_record")
public class DocRecord {

    @Id
    String id;

    String dataset;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    String doc;

    protected DocRecord() {}

    DocRecord(String dataset, String id, String doc) {
        this.dataset = dataset;
        this.id = id;
        this.doc = doc;
    }
}

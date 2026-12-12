package tech.openpredicate.jpa;

import java.util.List;
import tools.jackson.databind.JsonNode;
import tech.openpredicate.StrictJson;

/**
 * A value in a {@code jsonb} document: the document at a path, or an element of an array in it.
 * SQL NULL is a member that is not there (§3.4); JSON null is the jsonb value {@code null}.
 */
final class Doc {

    /** {@code jsonb_typeof}'s names are §4.3's classes. */
    static final List<String> CLASSES = List.of("string", "number", "boolean", "null", "array", "object");

    final Sql expr;
    final boolean canBeAbsent;
    /** The path from the record to here, for naming paths inside a quantifier (§3.5). */
    final List<Object> segments;

    Doc(Sql expr, boolean canBeAbsent, List<Object> segments) {
        this.expr = expr;
        this.canBeAbsent = canBeAbsent;
        this.segments = segments;
    }

    static Doc root() {
        return new Doc(Sql.document(), true, List.of());
    }

    Sql missing() {
        return Sql.of("(", expr, " IS NULL)");
    }

    Sql type() {
        return Sql.of("jsonb_typeof(", expr, ")");
    }

    Sql isNull() {
        return isClass("null");
    }

    /** Absent, or null: what makes most operators UNKNOWN (§4.2). */
    Sql unknown() {
        return canBeAbsent ? Sql.of("(", missing(), " OR ", isNull(), ")") : isNull();
    }

    Sql isClass(String klass) {
        if (!CLASSES.contains(klass)) {
            throw new IllegalArgumentException(klass);
        }
        return Sql.of("(", type(), " = '" + klass + "')");
    }

    /** Equal to {@code operand} as jsonb, which is §5.1's structural equality: members irrespective of order, numbers by value. */
    Sql equals(JsonNode operand) {
        return Sql.of("(", expr, " = ", jsonb(operand), ")");
    }

    /**
     * Ordered against a number or a string, given that the value is of the operand's class.
     * Numbers as jsonb, which orders them numerically. Strings as text under the "C" collation:
     * jsonb and text otherwise order by the database's collation, and §5.2 asks for code point
     * order, which is UTF-8 byte order.
     */
    Sql ordered(String sqlOperator, JsonNode operand) {
        if (operand.isString()) {
            return Sql.of("(", text(), " COLLATE \"C\" " + sqlOperator + " cast(", Sql.param(operand.asString()), " as text))");
        }
        return Sql.of("(", expr, " " + sqlOperator + " ", jsonb(operand), ")");
    }

    /** A string value as text, without its quotes. */
    Sql text() {
        return Sql.of("(", expr, " #>> cast('{}' as text[]))");
    }

    /**
     * {@code ->} per segment: a key as text, which only an object answers, and an index as an
     * integer, which only an array answers. {@code #>} would let a key "0" index an array.
     */
    Doc at(List<Object> path) {
        Sql e = expr;
        for (Object segment : path) {
            e = segment instanceof Integer index
                    ? Sql.of("(", e, " -> cast(", Sql.param(index), " as integer))")
                    : Sql.of("(", e, " -> cast(", Sql.param(segment), " as text))");
        }
        return new Doc(e, true, Paths.concat(segments, path));
    }

    // Both raise on anything but an array. The compiler only reaches them inside a CASE whose
    // condition is that the value is one, and PostgreSQL evaluates a CASE branch only when it is
    // taken (the exception, constant folding, cannot apply to a value read from a row).

    /** {@code jsonb_array_elements} over this value, as a FROM item named {@code alias}. */
    Sql each(String alias) {
        return Sql.of("jsonb_array_elements(", expr, ") AS " + alias + "(value)");
    }

    /** The element of {@link #each}, which is present by construction. */
    Doc element(String alias) {
        return new Doc(Sql.text(alias + ".value"), false, segments);
    }

    Sql length() {
        return Sql.of("jsonb_array_length(", expr, ")");
    }

    static Sql jsonb(JsonNode value) {
        return Sql.of("cast(", Sql.param(StrictJson.MAPPER.writeValueAsString(value)), " as jsonb)");
    }
}

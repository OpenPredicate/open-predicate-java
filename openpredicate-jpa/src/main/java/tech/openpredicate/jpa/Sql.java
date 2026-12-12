package tech.openpredicate.jpa;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A fragment of PostgreSQL with a {@code ?} for each argument. The text is the compiler's own;
 * nothing a filter supplies is ever part of it (§7). Each argument is either a value, which is
 * bound as a JDBC parameter, or {@link #DOCUMENT}, the column of the record's JSON document.
 */
final class Sql {

    /** The argument that stands for the document column. */
    static final Object DOCUMENT = new Object() {
        @Override
        public String toString() {
            return "DOCUMENT";
        }
    };

    /** A value to bind as a parameter. */
    record Bound(Object value) {}

    final String text;
    final List<Object> args;

    private Sql(String text, List<Object> args) {
        this.text = text;
        this.args = args;
    }

    /** Constant SQL, with no arguments. */
    static Sql text(String text) {
        if (text.indexOf('?') >= 0) {
            throw new IllegalArgumentException("a placeholder in constant SQL: " + text);
        }
        return new Sql(text, List.of());
    }

    /** A bound parameter. */
    static Sql param(Object value) {
        return new Sql("?", List.of(new Bound(value)));
    }

    /** The document column. */
    static Sql document() {
        return new Sql("?", List.of(DOCUMENT));
    }

    /** The concatenation of {@code parts}: each a {@link String} of constant SQL or an {@link Sql}. */
    static Sql of(Object... parts) {
        StringBuilder text = new StringBuilder();
        List<Object> args = new ArrayList<>();
        for (Object part : parts) {
            if (part instanceof Sql sql) {
                text.append(sql.text);
                args.addAll(sql.args);
            } else if (part instanceof String constant) {
                if (constant.indexOf('?') >= 0) {
                    throw new IllegalArgumentException("a placeholder in constant SQL: " + constant);
                }
                text.append(constant);
            } else {
                throw new IllegalArgumentException("not SQL: " + part);
            }
        }
        return new Sql(text.toString(), Collections.unmodifiableList(args));
    }

    /** {@code parts} joined by {@code separator}, in parentheses. */
    static Sql join(String separator, List<Sql> parts) {
        List<Object> out = new ArrayList<>();
        out.add("(");
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                out.add(separator);
            }
            out.add(parts.get(i));
        }
        out.add(")");
        return of(out.toArray());
    }

    @Override
    public String toString() {
        return text + " " + args;
    }
}

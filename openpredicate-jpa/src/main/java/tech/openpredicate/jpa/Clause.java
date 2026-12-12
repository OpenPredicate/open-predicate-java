package tech.openpredicate.jpa;

import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import java.util.ArrayList;
import java.util.List;

/**
 * A compiled clause, which evaluates to TRUE, FALSE or UNKNOWN (§4.1). UNKNOWN is SQL's NULL: a
 * comparison with NULL is NULL, NOT NULL is NULL, and a WHERE clause keeps only TRUE, so the
 * three-valued logic of §4.1 is SQL's own.
 *
 * <p>A clause over the JSON document is a fragment of SQL ({@link #sql()}), and so is any
 * combination of them, so that a quantifier over a document array can be one subquery. A clause
 * over a typed attribute is a JPA criteria predicate.
 */
interface Clause {

    Predicate predicate(Render r);

    /** This clause as one SQL fragment, or null if a typed attribute is part of it. */
    default Sql sql() {
        return null;
    }

    static Clause of(Sql sql) {
        return new Fragment(sql);
    }

    Clause TRUE = new Constant(Sql.text("true"), 1);
    Clause FALSE = new Constant(Sql.text("false"), 0);
    Clause UNKNOWN = new Constant(Sql.text("cast(null as boolean)"), -1);

    static Clause and(List<Clause> parts) {
        return parts.size() == 1 ? parts.get(0) : new Junction(parts, true);
    }

    static Clause or(List<Clause> parts) {
        return parts.size() == 1 ? parts.get(0) : new Junction(parts, false);
    }

    static Clause not(Clause clause) {
        return new Not(clause);
    }

    /** §4.6: this clause, with UNKNOWN resolved to {@code value}. */
    static Clause unknownAs(Clause clause, boolean value) {
        return new UnknownAs(clause, value);
    }

    /** A fragment of SQL over the document. */
    record Fragment(Sql sql) implements Clause {
        @Override
        public Predicate predicate(Render r) {
            return r.fragment(sql);
        }
    }

    final class Constant implements Clause {
        private final Sql sql;
        private final int value;

        private Constant(Sql sql, int value) {
            this.sql = sql;
            this.value = value;
        }

        @Override
        public Predicate predicate(Render r) {
            return value == 1 ? r.cb.conjunction() : value == 0 ? r.cb.disjunction() : r.fragment(sql);
        }

        @Override
        public Sql sql() {
            return sql;
        }
    }

    final class Junction implements Clause {
        private final List<Clause> parts;
        private final boolean and;
        private final Sql sql;

        Junction(List<Clause> parts, boolean and) {
            this.parts = List.copyOf(parts);
            this.and = and;
            List<Sql> fragments = new ArrayList<>();
            for (Clause part : parts) {
                if (part.sql() == null) {
                    fragments = null;
                    break;
                }
                fragments.add(part.sql());
            }
            this.sql = fragments == null ? null : Sql.join(and ? " AND " : " OR ", fragments);
        }

        @Override
        public Predicate predicate(Render r) {
            if (sql != null) {
                return r.fragment(sql);
            }
            Predicate[] predicates = parts.stream().map(p -> p.predicate(r)).toArray(Predicate[]::new);
            return and ? r.cb.and(predicates) : r.cb.or(predicates);
        }

        @Override
        public Sql sql() {
            return sql;
        }
    }

    final class Not implements Clause {
        private final Clause clause;
        private final Sql sql;

        Not(Clause clause) {
            this.clause = clause;
            this.sql = clause.sql() == null ? null : Sql.of("(NOT ", clause.sql(), ")");
        }

        @Override
        public Predicate predicate(Render r) {
            return sql != null ? r.fragment(sql) : negate(r, clause.predicate(r));
        }

        @Override
        public Sql sql() {
            return sql;
        }
    }

    final class UnknownAs implements Clause {
        private final Clause clause;
        private final boolean value;
        private final Sql sql;

        UnknownAs(Clause clause, boolean value) {
            this.clause = clause;
            this.value = value;
            this.sql = clause.sql() == null ? null : Sql.of("coalesce(", clause.sql(), value ? ", true)" : ", false)");
        }

        @Override
        public Predicate predicate(Render r) {
            if (sql != null) {
                return r.fragment(sql);
            }
            return twoValued(r, clause.predicate(r), value);
        }

        @Override
        public Sql sql() {
            return sql;
        }
    }

    /**
     * NOT {@code p}. Hibernate 7.4 negates a comparison that is already negated into a negated one
     * ({@code SqmComparisonPredicate}'s negating constructor always sets {@code negated}), so that
     * {@code cb.not(cb.not(a = b))} is {@code a <> b}. Negating a one-member conjunction instead
     * gives a {@code SqmNegatedPredicate}, which is right, and renders as {@code not(p)}.
     */
    static Predicate negate(Render r, Predicate p) {
        return r.cb.not(r.cb.and(p));
    }

    /**
     * {@code p}, with UNKNOWN read as {@code unknown}: TRUE or FALSE, never NULL. Written as a
     * CASE, whose WHEN takes only TRUE, so that it needs nothing beyond JPA's criteria.
     */
    static Predicate twoValued(Render r, Predicate p, boolean unknown) {
        Expression<Boolean> resolved = unknown
                ? r.cb.<Boolean>selectCase().when(negate(r, p), r.cb.literal(false)).otherwise(r.cb.literal(true))
                : r.cb.<Boolean>selectCase().when(p, r.cb.literal(true)).otherwise(r.cb.literal(false));
        return r.cb.isTrue(resolved);
    }
}

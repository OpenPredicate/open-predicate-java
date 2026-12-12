package tech.openpredicate.jpa;

import jakarta.persistence.criteria.CommonAbstractCriteria;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.ParameterExpression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import org.hibernate.dialect.PostgreSQLDialect;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.hibernate.query.sqm.internal.SqmCriteriaNodeBuilder;

/**
 * Where a compiled clause is turned into a JPA predicate: the query it belongs to, and the
 * {@code From} its typed paths start at, which is the record's root or, inside a quantifier, an
 * element.
 */
final class Render {

    final HibernateCriteriaBuilder cb;
    final CommonAbstractCriteria query;
    final From<?, ?> base;
    final Root<?> root;
    final String document;
    private final Map<From<?, ?>, Map<String, Join<?, ?>>> joins = new IdentityHashMap<>();

    private Render(HibernateCriteriaBuilder cb, CommonAbstractCriteria query, From<?, ?> base, Root<?> root, String document) {
        this.cb = cb;
        this.query = query;
        this.base = base;
        this.root = root;
        this.document = document;
    }

    static Render of(jakarta.persistence.criteria.CriteriaBuilder builder, CommonAbstractCriteria query, Root<?> root, String document) {
        if (!(builder instanceof HibernateCriteriaBuilder cb)) {
            throw new IllegalStateException("OpenPredicate's JPA compiler needs Hibernate ORM 7; the CriteriaBuilder is a "
                    + builder.getClass().getName());
        }
        if (builder instanceof SqmCriteriaNodeBuilder nodes && !(nodes.getQueryEngine().getDialect() instanceof PostgreSQLDialect)) {
            throw new IllegalStateException("OpenPredicate's JPA compiler supports PostgreSQL only: its string order (§5.2), "
                    + "pattern matching (§5.5) and document reads are PostgreSQL's. The dialect is "
                    + nodes.getQueryEngine().getDialect().getClass().getName());
        }
        // §7: operands are bound parameters. Hibernate inlines value() under
        // hibernate.criteria.value_handling_mode=inline, so refuse to run there rather than inline.
        if (!(cb.value("probe") instanceof ParameterExpression<?>)) {
            throw new IllegalStateException("hibernate.criteria.value_handling_mode is INLINE, which would write "
                    + "operands into the SQL; OpenPredicate requires BIND (SPEC.md §7)");
        }
        if (query == null) {
            throw new IllegalStateException("a filter needs the query it restricts, to correlate subqueries");
        }
        return new Render(cb, query, root, root, document);
    }

    /** A scope over an element of a collection, inside the subquery {@code subquery}. */
    Render element(Subquery<?> subquery, From<?, ?> element) {
        return new Render(cb, subquery, element, root, document);
    }

    /** {@code value} as a bound parameter. */
    <V> Expression<V> bind(V value) {
        return cb.value(value);
    }

    /** A left join from {@code from} to {@code attribute}, made once per scope. */
    Join<?, ?> join(From<?, ?> from, String attribute) {
        return joins.computeIfAbsent(from, f -> new HashMap<>())
                .computeIfAbsent(attribute, a -> from.join(a, JoinType.LEFT));
    }

    /** The predicate an SQL fragment stands for. */
    Predicate fragment(Sql sql) {
        Expression<?>[] args = new Expression<?>[sql.args.size()];
        for (int i = 0; i < args.length; i++) {
            Object arg = sql.args.get(i);
            if (arg == Sql.DOCUMENT) {
                args[i] = root.get(document);
            } else {
                args[i] = bind(((Sql.Bound) arg).value());
            }
        }
        return cb.isTrue(cb.sql(sql.text, Boolean.class, args));
    }
}

package tech.openpredicate.jpa;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.data.jpa.domain.Specification;
import tools.jackson.databind.JsonNode;

/**
 * Compiles an OpenPredicate filter to a Spring Data JPA {@link Specification}, with every operand
 * and every JSON path segment bound as a parameter (SPEC.md §7).
 *
 * <pre>{@code
 * Specification<Pet> spec = OpenPredicateSpecifications.compile(filter, pets);
 * Page<Pet> page = repository.findAll(spec, PageRequest.of(0, 20, Sort.by("name")));
 * }</pre>
 *
 * <p>Run {@link tech.openpredicate.FilterValidator} first: this assumes a filter the grammar
 * accepts. {@code compile} checks the filter against the binding and the entity's attributes, and
 * throws a {@link tech.openpredicate.Problem} for a path the binding does not allow
 * ({@code unknown-field}), an operator outside the profiles or one a path's storage cannot answer
 * ({@code unsupported-operator}), and an operand a typed attribute cannot hold
 * ({@code invalid-operand}). It never drops a clause it cannot compile: that would widen the result
 * set (§2.1).
 *
 * <p>The specification needs Hibernate ORM 7 and PostgreSQL, and refuses to run on another
 * database or with {@code hibernate.criteria.value_handling_mode=inline}.
 */
public final class OpenPredicateSpecifications {

    /**
     * The profiles this compiler implements (§2.1): in full wherever the binding's storage can
     * answer them. What it cannot, it declines on that path ({@link JpaBinding#declinedOperators(String)}).
     */
    public static final Set<String> IMPLEMENTED_PROFILES =
            Collections.unmodifiableSet(new LinkedHashSet<>(List.of("core", "strings", "ranges", "collections")));

    private OpenPredicateSpecifications() {}

    /** {@code filter} as a specification, with every implemented profile, and pointers under {@code /filter}. */
    public static <T> Specification<T> compile(JsonNode filter, JpaBinding<T> binding) {
        return compile(filter, binding, Options.DEFAULT);
    }

    /** {@code filter} as a specification, offering {@code options.profiles()}. */
    public static <T> Specification<T> compile(JsonNode filter, JpaBinding<T> binding, Options options) {
        Objects.requireNonNull(filter, "filter");
        Objects.requireNonNull(binding, "binding");
        Objects.requireNonNull(options, "options");
        Clause clause = new Compiler(binding, options).compile(filter);
        return new Compiled<>(clause, binding.documentAttribute(), filter.toString());
    }

    private static final class Compiled<T> implements Specification<T> {
        private final transient Clause clause;
        private final String document;
        private final String filter;

        Compiled(Clause clause, String document, String filter) {
            this.clause = clause;
            this.document = document;
            this.filter = filter;
        }

        @Override
        public Predicate toPredicate(Root<T> root, CriteriaQuery<?> query, CriteriaBuilder cb) {
            Render r = Render.of(cb, query, root, document);
            // A one-member conjunction, so that a caller's cb.not() or Specification.not() is right:
            // see Clause.negate.
            return r.cb.and(clause.predicate(r));
        }

        @Override
        public String toString() {
            return "OpenPredicate" + filter;
        }
    }
}

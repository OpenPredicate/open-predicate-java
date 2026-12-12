package tech.openpredicate.jpa;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Root;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.hibernate.jpa.HibernatePersistenceConfiguration;
import org.hibernate.tool.schema.Action;
import org.springframework.data.jpa.domain.Specification;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * One PostgreSQL for the whole test run, started on first use; Testcontainers removes it. The
 * image's default collation is en_US.utf8, not C, so that a string comparison that forgets
 * {@code COLLATE "C"} gives a different answer.
 */
final class Postgres {

    static final PostgreSQLContainer CONTAINER = new PostgreSQLContainer("postgres:17");

    private static EntityManagerFactory factory;

    private Postgres() {}

    static synchronized EntityManagerFactory factory() {
        if (factory == null) {
            CONTAINER.start();
            factory = new HibernatePersistenceConfiguration("openpredicate-test")
                    .managedClasses(DocRecord.class, HybridRecord.class, TypedRecord.class, Pet.class, Pet.Vaccination.class, Owner.class, Glyph.class)
                    .jdbcUrl(CONTAINER.getJdbcUrl())
                    .jdbcCredentials(CONTAINER.getUsername(), CONTAINER.getPassword())
                    .schemaToolingAction(Action.CREATE_DROP)
                    .property("hibernate.session_factory.statement_inspector", Inspector.class.getName())
                    .createEntityManagerFactory();
        }
        return factory;
    }

    static void transaction(Consumer<EntityManager> work) {
        try (EntityManager em = factory().createEntityManager()) {
            em.getTransaction().begin();
            work.accept(em);
            em.getTransaction().commit();
        }
    }

    /** The ids of the {@code type} records in {@code dataset} that {@code spec} selects, sorted. */
    static <T> List<String> ids(Class<T> type, Specification<T> spec, String dataset) {
        try (EntityManager em = factory().createEntityManager()) {
            CriteriaBuilder cb = em.getCriteriaBuilder();
            CriteriaQuery<String> query = cb.createQuery(String.class);
            Root<T> root = query.from(type);
            query.select(root.get("id"));
            if (dataset != null) {
                query.where(cb.and(spec.toPredicate(root, query, cb), cb.equal(root.get("dataset"), dataset)));
            } else {
                query.where(spec.toPredicate(root, query, cb));
            }
            TypedQuery<String> typed = em.createQuery(query);
            List<String> ids = new ArrayList<>(typed.getResultList());
            ids.sort(null);
            return ids;
        }
    }
}

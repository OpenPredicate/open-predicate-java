package tech.openpredicate.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Parameter;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Root;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.jpa.HibernatePersistenceConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.domain.Specification;
import tools.jackson.databind.JsonNode;

/**
 * §7: every operand, and every segment of a JSON path, reaches PostgreSQL as a bound parameter.
 * Checked on the SQL Hibernate prepares, which a {@code StatementInspector} records, and on the
 * parameters of the query.
 */
class InjectionTest {

    static final String HOSTILE = "'; DROP TABLE op_doc_record; --";
    static final String HOSTILE_KEY = "x'); DROP TABLE op_pet; --";

    @BeforeAll
    static void load() {
        Postgres.factory();
        Records.load("injection", Spec.parse("[{\"id\": \"i1\", \"name\": " + json(HOSTILE) + ", " + json(HOSTILE_KEY) + ": 1}]"), false, false);
    }

    /** The SQL {@code spec} became, and the values bound to its parameters. */
    record Prepared(String sql, List<Object> values, List<String> ids) {}

    static <T> Prepared prepare(Class<T> type, Specification<T> spec) {
        try (EntityManager em = Postgres.factory().createEntityManager()) {
            CriteriaBuilder cb = em.getCriteriaBuilder();
            CriteriaQuery<String> query = cb.createQuery(String.class);
            Root<T> root = query.from(type);
            query.select(root.get("id")).where(spec.toPredicate(root, query, cb));
            TypedQuery<String> typed = em.createQuery(query);
            List<Object> values = new ArrayList<>();
            for (Parameter<?> parameter : typed.getParameters()) {
                values.add(typed.getParameterValue(parameter));
            }
            Inspector.STATEMENTS.clear();
            List<String> ids = typed.getResultList();
            assertEquals(1, Inspector.STATEMENTS.size(), Inspector.STATEMENTS.toString());
            return new Prepared(Inspector.STATEMENTS.get(0), values, ids);
        }
    }

    @Test
    void operandsAndPathSegmentsAreBoundInTheDocument() {
        JsonNode filter = Spec.parse("""
                {"$and": [
                  {"name": {"$in": [%1$s]}},
                  {"name": {"$like": %1$s}},
                  {"name": {"$ilike": %1$s}},
                  {"name": {"$lt": %1$s}},
                  {"name": {"$startsWith": %1$s}},
                  {"name": {"$endsWith": %1$s}},
                  {"name": {"$contains": %1$s}},
                  {"meta": {"$eq": {"k": %1$s}}},
                  {"tags": {"$some": {"$eq": %1$s}}},
                  {"tags": {"$hasAll": [%1$s]}},
                  {"items": {"$some": {"sku": %1$s}}},
                  {"%2$s": {"$exists": true}}
                ]}""".formatted(json(HOSTILE), HOSTILE_KEY));
        JpaBinding<DocRecord> binding = JpaBinding.builder(DocRecord.class)
                .fields("name", "meta", "tags", "items", "items.sku", HOSTILE_KEY).document("doc").build();
        Prepared prepared = prepare(DocRecord.class, OpenPredicateSpecifications.compile(filter, binding));
        assertFalse(prepared.sql().contains("DROP"), prepared.sql());
        // No key of the path is in the SQL either: "name", "meta", "sku" are parameters.
        for (String key : List.of("name", "meta", "tags", "items", "sku")) {
            assertFalse(prepared.sql().contains(key), key + " in " + prepared.sql());
        }
        assertTrue(prepared.values().contains(HOSTILE), prepared.values().toString());
        assertTrue(prepared.values().contains(HOSTILE_KEY), prepared.values().toString());
        assertTrue(prepared.values().contains("name"), prepared.values().toString());
        assertTrue(prepared.values().contains("{\"k\":\"" + HOSTILE.replace("\"", "\\\"") + "\"}"), prepared.values().toString());
        assertEquals(List.of(), prepared.ids());
    }

    @Test
    void operandsAreBoundOnTypedAttributes() {
        JsonNode filter = Spec.parse("""
                {"$or": [
                  {"name": {"$in": [%1$s]}},
                  {"name": {"$like": %1$s}},
                  {"name": {"$nilike": %1$s}},
                  {"name": {"$gte": %1$s}},
                  {"name": {"$startsWith": %1$s}},
                  {"name": {"$endsWith": %1$s}},
                  {"name": {"$contains": %1$s}},
                  {"tags": {"$hasAll": [%1$s]}},
                  {"vaccinations": {"$some": {"vaccine": {"$ne": %1$s}}}},
                  {"shelter.city": %1$s},
                  {"owner.name": %1$s}
                ]}""".formatted(json(HOSTILE)));
        Prepared prepared = prepare(Pet.class, OpenPredicateSpecifications.compile(filter, TypedTest.PETS));
        assertFalse(prepared.sql().contains("DROP"), prepared.sql());
        assertTrue(prepared.values().contains(HOSTILE), prepared.values().toString());
        assertTrue(prepared.values().stream().filter(HOSTILE::equals).count() >= 11, prepared.values().toString());
    }

    @Test
    void hibernateInlinesALiteralWhichIsWhyOperandsAreValues() {
        try (EntityManager em = Postgres.factory().createEntityManager()) {
            CriteriaBuilder cb = em.getCriteriaBuilder();
            CriteriaQuery<String> query = cb.createQuery(String.class);
            Root<Pet> root = query.from(Pet.class);
            query.select(root.get("id")).where(cb.equal(root.get("name"), cb.literal("literally")));
            Inspector.STATEMENTS.clear();
            em.createQuery(query).getResultList();
            assertTrue(Inspector.STATEMENTS.get(0).contains("'literally'"), Inspector.STATEMENTS.get(0));
        }
    }

    @Test
    void theStoreIsIntact() {
        assertEquals(List.of("i1"), Postgres.ids(DocRecord.class,
                OpenPredicateSpecifications.compile(Spec.parse("{\"name\": " + json(HOSTILE) + "}"),
                        JpaBinding.builder(DocRecord.class).fields("name").document("doc").build()), "injection"));
        assertEquals(List.of(), Postgres.ids(Pet.class, OpenPredicateSpecifications.compile(Spec.parse("{\"name\": " + json(HOSTILE) + "}"),
                TypedTest.PETS), null).stream().filter(id -> id.startsWith("i")).toList());
    }

    /** Hibernate's inline mode writes value() into the SQL, so the compiler refuses to run under it. */
    @Test
    void inlineValueHandlingIsRefused() {
        EntityManagerFactory inline = new HibernatePersistenceConfiguration("openpredicate-inline")
                .managedClasses(DocRecord.class)
                .jdbcUrl(Postgres.CONTAINER.getJdbcUrl())
                .jdbcCredentials(Postgres.CONTAINER.getUsername(), Postgres.CONTAINER.getPassword())
                .property("hibernate.criteria.value_handling_mode", "inline")
                .createEntityManagerFactory();
        try (inline; EntityManager em = inline.createEntityManager()) {
            Specification<DocRecord> spec = OpenPredicateSpecifications.compile(Spec.parse("{\"name\": \"x\"}"),
                    JpaBinding.builder(DocRecord.class).fields("name").document("doc").build());
            CriteriaBuilder cb = em.getCriteriaBuilder();
            CriteriaQuery<DocRecord> query = cb.createQuery(DocRecord.class);
            Root<DocRecord> root = query.from(DocRecord.class);
            IllegalStateException refused = assertThrows(IllegalStateException.class, () -> spec.toPredicate(root, query, cb));
            assertTrue(refused.getMessage().contains("value_handling_mode"), refused.getMessage());
        }
    }

    static String json(String text) {
        return tech.openpredicate.StrictJson.MAPPER.writeValueAsString(text);
    }
}

package tech.openpredicate.jpa;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What a filter may name, and where each path is stored. Immutable and thread-safe.
 *
 * <pre>{@code
 * JpaBinding<Pet> pets = JpaBinding.builder(Pet.class)
 *         .fields("name", "status", "born", "tags", "shelter.*", "vaccinations.vaccine")
 *         .field("$$rate", "rate")             // a filter path stored under another attribute name
 *         .build();
 * }</pre>
 *
 * <p>{@link #fields()} is the allowlist (§3.5), and it is required: an allowlist nobody configured
 * is one that allows everything. An entry ending in {@code .*} exposes every path under it. A
 * path inside a quantifier is named from the record, so {@code vaccinations.vaccine} for
 * {@code {"vaccinations": {"$some": {"vaccine": "rabies"}}}}.
 *
 * <p>A path whose first key is a persistent attribute of the entity is a <b>typed</b> path: it
 * goes through embeddables, associations to one entity and, with an index, lists with an
 * {@code @OrderColumn}, and it ends at a basic attribute, an embeddable, an association or a
 * collection ({@code @ElementCollection}, {@code @OneToMany}, {@code @ManyToMany}), which the
 * collection operators quantify over. Every other path is read from the {@link
 * Builder#document(String) document}, a {@code jsonb} attribute holding the record as JSON.
 *
 * <p>A column holds one NULL where a record has two states, a member that is null and one that is
 * absent (§4.2). Each typed basic attribute says which one NULL is, and {@code $exists} is
 * answered from that: by default NULL is <b>null</b>, so the member is there whenever the path
 * reaches it; {@link Builder#absentWhenNull(String...)} makes NULL <b>absent</b>; and {@link
 * Builder#presence(String, String)} keeps both, with a boolean attribute that says whether the
 * member is there. A path through an embeddable or an association that is null, or a position a
 * list does not have, reaches nothing (§3.4).
 */
public final class JpaBinding<T> {

    private final Class<T> entityType;
    private final Set<String> fields;
    private final List<Mapping> mappings;
    private final Map<String, String> attributePaths;
    private final String document;
    final Model.Managed managed;

    private final Map<String, Absence> absences;

    /** A filter path stored under another attribute path. */
    private record Mapping(List<String> filter, List<String> attribute) {}

    /**
     * How a typed attribute stores a member the record does not have (§4.2). {@code path} is the
     * filter path, {@code attributePath} the entity attribute path it is stored at, and {@code
     * flag}, when there is one, the boolean attribute beside it that is true when the member is
     * there. Without a flag, NULL is absent.
     */
    public record Absence(String path, String attributePath, String flag) {}

    /** Where a path is stored. */
    sealed interface Location permits Attribute, Document, Nowhere {}

    /** In typed attributes, at these attribute names and indexes. */
    record Attribute(List<Object> segments) implements Location {}

    /** In the document. */
    record Document() implements Location {}

    /** Nowhere this binding can read. */
    record Nowhere() implements Location {}

    private JpaBinding(Builder<T> builder) {
        this.entityType = builder.entityType;
        this.managed = Model.managed(entityType);
        this.document = builder.document;
        List<Mapping> mappings = new ArrayList<>();
        for (Map.Entry<String, String> mapped : builder.mapped.entrySet()) {
            List<Object> filter = Paths.parse(stripWildcard(mapped.getKey()));
            List<Object> attribute = Paths.parse(stripWildcard(mapped.getValue()));
            if (filter.size() != Paths.keys(filter).size() || attribute.size() != Paths.keys(attribute).size()) {
                throw new IllegalArgumentException("a mapped path names keys only, not indexes: " + mapped);
            }
            mappings.add(new Mapping(Paths.keys(filter), Paths.keys(attribute)));
        }
        mappings.sort(Comparator.comparingInt((Mapping m) -> m.filter().size()).reversed());
        this.mappings = List.copyOf(mappings);

        if (document != null) {
            if (managed.attribute(document) == null) {
                throw new IllegalArgumentException(document + " is not a persistent attribute of " + entityType.getName());
            }
        }

        Set<String> fields = new LinkedHashSet<>();
        Map<String, String> attributePaths = new LinkedHashMap<>();
        for (String entry : builder.fields) {
            boolean wildcard = entry.endsWith(".*");
            List<Object> segments = Paths.parse(stripWildcard(entry));
            String form = Paths.keyForm(segments) + (wildcard ? ".*" : "");
            fields.add(form);
            Location location = locate(segments);
            if (location instanceof Nowhere) {
                throw new IllegalArgumentException("\"" + entry + "\" is not a persistent attribute of " + entityType.getName()
                        + (document == null ? ", and the binding has no document to read it from" : ""));
            }
            if (builder.mapped.containsKey(entry) && !(location instanceof Attribute)) {
                throw new IllegalArgumentException("\"" + entry + "\" is mapped to " + builder.mapped.get(entry)
                        + ", which is not a persistent attribute of " + entityType.getName());
            }
            if (location instanceof Attribute attribute) {
                Typed.Value value;
                try {
                    value = Typed.resolve(managed, null, attribute.segments(), entry, true);
                } catch (Typed.Unresolved unresolved) {
                    throw new IllegalArgumentException("\"" + entry + "\": " + unresolved.getMessage());
                }
                if (value instanceof Typed.Nothing) {
                    throw new IllegalArgumentException("\"" + entry + "\" can never hold a value: it goes into a scalar, "
                            + "or names a key of a collection outside a quantifier");
                }
                if (wildcard && value instanceof Typed.Basic) {
                    throw new IllegalArgumentException("\"" + entry + "\" exposes the paths under a basic attribute");
                }
                if (!wildcard && value instanceof Typed.Basic && sortable(attribute.segments())) {
                    attributePaths.put(form, String.join(".", Paths.keys(attribute.segments())));
                }
            }
        }
        if (fields.isEmpty()) {
            throw new IllegalArgumentException("a binding needs at least one field: the allowlist is required (§3.5)");
        }
        this.fields = Collections.unmodifiableSet(fields);
        this.attributePaths = Collections.unmodifiableMap(attributePaths);

        Map<String, Absence> absences = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : builder.absences.entrySet()) {
            String path = entry.getKey();
            String flag = entry.getValue();
            List<Object> segments = Paths.parse(path);
            if (segments.size() != Paths.keys(segments).size()) {
                throw new IllegalArgumentException("\"" + path + "\": name a member by its keys, without positions");
            }
            if (!allows(segments)) {
                throw new IllegalArgumentException("\"" + path + "\" is not one of the binding's fields");
            }
            if (!(locate(segments) instanceof Attribute attribute)) {
                throw new IllegalArgumentException("\"" + path + "\" is read from the document, which keeps absent and null apart already");
            }
            if (!(resolveForCheck(attribute.segments(), path) instanceof Typed.Basic)) {
                throw new IllegalArgumentException("\"" + path + "\" is not a basic attribute: only a basic attribute's NULL can mean absent");
            }
            if (flag != null) {
                List<Object> sibling = new ArrayList<>(attribute.segments());
                sibling.set(sibling.size() - 1, flag);
                if (!(resolveForCheck(sibling, flag) instanceof Typed.Basic basic) || basic.type().sort != BasicType.Sort.BOOLEAN) {
                    throw new IllegalArgumentException("\"" + flag + "\", the presence flag of \"" + path
                            + "\", is not a boolean attribute beside it");
                }
            }
            // Keyed by the attribute: how a column stores absence is the column's, whatever path names it.
            String stored = String.join(".", Paths.keys(attribute.segments()));
            absences.put(stored, new Absence(Paths.keyForm(segments), stored, flag));
        }
        this.absences = Collections.unmodifiableMap(absences);
    }

    private Typed.Value resolveForCheck(List<Object> segments, String what) {
        try {
            return Typed.resolve(managed, null, segments, what, true);
        } catch (Typed.Unresolved unresolved) {
            throw new IllegalArgumentException("\"" + what + "\": " + unresolved.getMessage());
        }
    }

    public static <T> Builder<T> builder(Class<T> entityType) {
        return new Builder<>(entityType);
    }

    public Class<T> entityType() {
        return entityType;
    }

    /** The allowlist, as filter paths in §3.2 form; an entry ending in {@code .*} exposes a subtree. */
    public Set<String> fields() {
        return fields;
    }

    /** The {@code jsonb} attribute paths not stored in typed attributes are read from, if any. */
    public Optional<String> document() {
        return Optional.ofNullable(document);
    }

    /**
     * The entity attribute path a filter path is stored at, for translating a sort order: the path
     * itself for {@code field(path)}, the attribute for {@code field(path, attributePath)}. Empty
     * for a path not listed on its own (one only reachable through a {@code .*} entry), one read
     * from the document, and one that is not a single basic value: an embeddable, an association,
     * a collection or a path through one.
     */
    public Optional<String> attributePath(String filterPath) {
        try {
            return Optional.ofNullable(attributePaths.get(Paths.keyForm(Paths.parse(filterPath))));
        } catch (IllegalArgumentException notAPath) {
            return Optional.empty();
        }
    }

    /**
     * The typed attributes whose NULL is not null (§4.2): absent, or absent unless a flag says
     * otherwise. Every other typed basic attribute reports NULL as null. A response that shows
     * records should leave out what this says is absent, so that a client sees the record the
     * filter was evaluated against.
     */
    public List<Absence> absences() {
        return List.copyOf(absences.values());
    }

    /**
     * Leaves out of {@code entity}, an entity as Jackson writes it, each member the binding stores
     * as absent, and each presence flag, so that what a client is shown is the record the filter
     * was evaluated against (§4.2): a NULL that is absent is no member, not {@code null}. Changes
     * {@code entity} in place and returns it.
     */
    public JsonNode omitAbsent(JsonNode entity) {
        for (Absence absence : absences.values()) {
            omit(entity, absence.attributePath().split("\\."), 0, absence.flag());
        }
        return entity;
    }

    private static void omit(JsonNode node, String[] keys, int i, String flag) {
        if (node.isArray()) {
            node.forEach(element -> omit(element, keys, i, flag));
            return;
        }
        if (!(node instanceof ObjectNode object)) {
            return;
        }
        if (i < keys.length - 1) {
            JsonNode next = object.get(keys[i]);
            if (next != null) {
                omit(next, keys, i + 1, flag);
            }
            return;
        }
        if (flag == null) {
            JsonNode value = object.get(keys[i]);
            if (value != null && value.isNull()) {
                object.remove(keys[i]);
            }
            return;
        }
        JsonNode present = object.remove(flag);
        if (present != null && !(present.isBoolean() && present.booleanValue())) {
            object.remove(keys[i]);
        }
    }

    /** How the record path {@code segments} (keys and positions) stores absence, or null for NULL is null. */
    Absence absence(List<Object> segments) {
        if (absences.isEmpty() || !(locate(segments) instanceof Attribute attribute)) {
            return null;
        }
        return absences.get(String.join(".", Paths.keys(attribute.segments())));
    }

    /** Whether a filter may name the path {@code segments}, from the record (§3.5). */
    boolean allows(List<Object> segments) {
        String form = Paths.keyForm(segments);
        if (fields.contains(form)) {
            return true;
        }
        for (String entry : fields) {
            if (entry.endsWith(".*")) {
                String subtree = entry.substring(0, entry.length() - 2);
                if (form.equals(subtree) || form.startsWith(subtree + ".")) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Where the record path {@code segments} is stored. */
    Location locate(List<Object> segments) {
        for (Mapping mapping : mappings) {
            List<String> filter = mapping.filter();
            if (segments.size() >= filter.size() && segments.subList(0, filter.size()).equals(filter)) {
                List<Object> attribute = new ArrayList<>(mapping.attribute());
                attribute.addAll(segments.subList(filter.size(), segments.size()));
                return new Attribute(List.copyOf(attribute));
            }
        }
        String head = (String) segments.get(0);
        if (!head.equals(document) && managed.attribute(head) != null) {
            return new Attribute(segments);
        }
        return document != null ? new Document() : new Nowhere();
    }

    String documentAttribute() {
        return document;
    }

    private boolean sortable(List<Object> segments) {
        if (segments.size() != Paths.keys(segments).size()) {
            return false;
        }
        Model.Managed m = managed;
        for (int i = 0; i < segments.size(); i++) {
            Model.Attr attr = m.attribute((String) segments.get(i));
            if (attr == null || attr.kind() == Model.Kind.COLLECTION) {
                return false;
            }
            if (i < segments.size() - 1) {
                m = attr.target();
            }
        }
        return true;
    }

    private static String stripWildcard(String path) {
        return path.endsWith(".*") ? path.substring(0, path.length() - 2) : path;
    }

    @Override
    public String toString() {
        return "JpaBinding[" + entityType.getSimpleName() + ", fields=" + fields + (document == null ? "" : ", document=" + document) + "]";
    }

    /** Configures a {@link JpaBinding}. */
    public static final class Builder<T> {
        private final Class<T> entityType;
        private final List<String> fields = new ArrayList<>();
        private final Map<String, String> mapped = new LinkedHashMap<>();
        private final Map<String, String> absences = new LinkedHashMap<>();
        private String document;

        private Builder(Class<T> entityType) {
            this.entityType = java.util.Objects.requireNonNull(entityType, "entityType");
        }

        /**
         * A filter path that is the entity attribute path of the same name: dots go through
         * embeddables and associations to one entity, and a collection attribute is quantified
         * over. If its first key is not an attribute, it is read from the document.
         */
        public Builder<T> field(String path) {
            fields.add(java.util.Objects.requireNonNull(path, "path"));
            return this;
        }

        /** A filter path stored at a different entity attribute path. With {@code .*}, a subtree. */
        public Builder<T> field(String path, String attributePath) {
            field(path);
            mapped.put(path, java.util.Objects.requireNonNull(attributePath, "attributePath"));
            return this;
        }

        public Builder<T> fields(String... paths) {
            for (String path : paths) {
                field(path);
            }
            return this;
        }

        /**
         * A {@code jsonb} attribute holding the record as a JSON document (for example
         * {@code @JdbcTypeCode(SqlTypes.JSON)} on a {@code jsonb} column). Every allowed path
         * that is not a typed attribute is read from it, keeping missing and null apart (§4.2).
         * PostgreSQL only.
         */
        public Builder<T> document(String attribute) {
            this.document = java.util.Objects.requireNonNull(attribute, "attribute");
            return this;
        }

        /**
         * Basic attributes whose NULL means the record has no such member (§4.2): {@code $exists}
         * is {@code IS NOT NULL}, and the member is never null, so {@code $isNull} is never TRUE.
         * Each is a filter path among the fields, named by its keys ({@code
         * vaccinations.boosterDue} for a member of a collection's elements). Without this, NULL
         * is null.
         */
        public Builder<T> absentWhenNull(String... paths) {
            for (String path : paths) {
                absences.put(java.util.Objects.requireNonNull(path, "path"), null);
            }
            return this;
        }

        /**
         * A basic attribute that keeps absent and null apart with a flag: {@code flagAttribute},
         * a {@code Boolean} attribute of the same entity or embeddable, is true when the record has
         * the member, which is then null if the attribute is NULL; false or NULL when it does not,
         * whatever the attribute holds.
         */
        public Builder<T> presence(String path, String flagAttribute) {
            absences.put(java.util.Objects.requireNonNull(path, "path"), java.util.Objects.requireNonNull(flagAttribute, "flagAttribute"));
            return this;
        }

        /** @throws IllegalArgumentException if a field is not a path, or not stored anywhere this binding can read */
        public JpaBinding<T> build() {
            return new JpaBinding<>(this);
        }
    }
}

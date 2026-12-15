package tech.openpredicate.spring.boot;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.springframework.core.io.Resource;
import tech.openpredicate.FilterValidator;
import tech.openpredicate.Grammar;
import tech.openpredicate.Limits;
import tech.openpredicate.StrictJson;
import tech.openpredicate.jpa.JpaBinding;
import tech.openpredicate.schema.FilterSchemaGenerator;
import tech.openpredicate.schema.FilterSchemaOptions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * One searchable resource: an entity type, the {@link JpaBinding} that says which paths a filter may
 * name and where each lives, and the validator built from the resource's generated filter schema.
 *
 * <p>Declare one as a bean for full control over the binding, or under {@code openpredicate.resources}
 * in configuration. Instances are immutable.
 *
 * <p>The filter schema and capability document say what the resource schema allows; the binding
 * may accept less. Where it declines an operator on a path it exposes ({@link
 * JpaBinding#declinedOperators(String)}: {@code $exists} on a column that cannot tell absent from
 * null, what would compare a private member), the operator is left out of that path in both, and a
 * profile holding it is left out of {@code profiles}, which lists a profile only where it is
 * implemented in full (§2.1). The capability document is optional (§2.2): without one, the
 * endpoint still answers every rejection with what to write instead (§8).
 *
 * <pre>{@code
 * @Bean
 * SearchResource<Pet> pets(@Value("classpath:pet.filter.json") Resource schema) {
 *     return SearchResource.builder("pets", Pet.class)
 *             .binding(b -> b.fields("name", "status", "tags").field("city", "shelter.city"))
 *             .filterSchema(schema)
 *             .endpoint("/pets/search")
 *             .build();
 * }
 * }</pre>
 */
public final class SearchResource<T> {

    private final String name;
    private final JpaBinding<T> binding;
    private final JsonNode filterSchema;
    private final JsonNode capabilities;
    private final FilterValidator validator;
    private final String filterMember;
    private final String endpoint;
    private final List<String> responseFields;
    private final List<String> warnings;

    private SearchResource(Builder<T> builder) {
        this.name = builder.name;
        this.binding = builder.bindingBuilder.build();
        FilterSchemaGenerator.Result generated = builder.resourceSchema == null ? null
                : FilterSchemaGenerator.generateFilterSchema(builder.resourceSchema, builder.generatorOptions);
        this.filterSchema = asBound(builder.filterSchema != null ? builder.filterSchema : generated == null ? null : generated.schema(), binding);
        this.capabilities = asBound(builder.capabilities != null ? builder.capabilities : generated == null ? null : generated.capabilities(),
                binding);
        this.warnings = generated == null ? List.of() : List.copyOf(generated.warnings());
        this.filterMember = builder.filterMember;
        this.validator = FilterValidator.builder()
                .filterSchema(filterSchema)
                .capabilities(capabilities)
                .limits(builder.limits)
                .pointerPrefix("/" + filterMember)
                .build();
        this.endpoint = builder.endpoint;
        this.responseFields = builder.responseFields == null ? defaultResponseFields(binding) : List.copyOf(builder.responseFields);
    }

    public static <T> Builder<T> builder(String name, Class<T> entityType) {
        return new Builder<>(name, entityType);
    }

    public String name() {
        return name;
    }

    public Class<T> entityType() {
        return binding.entityType();
    }

    public JpaBinding<T> binding() {
        return binding;
    }

    public FilterValidator validator() {
        return validator;
    }

    /** The member of the request body that holds the filter, {@code filter} by default. */
    public String filterMember() {
        return filterMember;
    }

    public Optional<JsonNode> filterSchema() {
        return Optional.ofNullable(filterSchema);
    }

    public Optional<JsonNode> capabilities() {
        return Optional.ofNullable(capabilities);
    }

    /** The path of the search endpoint, if this resource has one. Endpoints are opt-in. */
    public Optional<String> endpoint() {
        return Optional.ofNullable(endpoint);
    }

    /** What the generator warned about, when the filter schema was generated from a resource schema. */
    public List<String> warnings() {
        return warnings;
    }

    /** The top-level members the search endpoint returns for each record. */
    public List<String> responseFields() {
        return responseFields;
    }

    /**
     * {@code id} and the first segment of every allowlisted path: a record's response carries
     * what a client may filter on, and nothing the binding keeps private.
     */
    static List<String> defaultResponseFields(JpaBinding<?> binding) {
        Set<String> out = new LinkedHashSet<>();
        out.add("id");
        for (String field : binding.fields()) {
            String first = field.split("[.\\[]", 2)[0];
            if (!first.isEmpty() && !first.equals("*")) {
                out.add(first);
            }
        }
        return new ArrayList<>(out);
    }

    /**
     * {@code document}, a filter schema or a capability document, less what {@code binding}
     * declines: the operators it declines on a path are taken out of that path's constraint, or
     * its {@code operators}, and a profile holding one out of {@code profiles}.
     */
    static JsonNode asBound(JsonNode document, JpaBinding<?> binding) {
        if (document == null) {
            return null;
        }
        ObjectNode out = (ObjectNode) document.deepCopy();
        Set<String> declined = new LinkedHashSet<>();
        if (out.has("fields")) {
            for (Map.Entry<String, JsonNode> field : out.get("fields").properties()) {
                if (binding.isQueryable(field.getKey()) && field.getValue().get("operators") instanceof ArrayNode operators) {
                    remove(operators, binding.declinedOperators(field.getKey()), declined);
                }
            }
        } else {
            constraints(out, out, "", binding, declined);
        }
        if (!declined.isEmpty() && out.get("profiles") instanceof ArrayNode profiles) {
            JsonNode grouping = Grammar.schema().get("x-profiles");
            for (int i = profiles.size() - 1; i >= 0; i--) {
                for (JsonNode op : grouping.path(profiles.get(i).asString())) {
                    if (declined.contains(op.asString())) {
                        profiles.remove(i);
                        break;
                    }
                }
            }
        }
        return out;
    }

    /** Takes what the binding declines out of each path's constraint in a filter schema, inside quantifiers too. */
    private static void constraints(ObjectNode root, JsonNode filter, String prefix, JpaBinding<?> binding, Set<String> declined) {
        for (Map.Entry<String, JsonNode> member : filter.path("properties").properties()) {
            String name = member.getKey();
            if (name.startsWith("$") && !name.startsWith("$$")) {
                continue;
            }
            String path = prefix.isEmpty() ? name : prefix + "." + (name.startsWith("$$") ? name.substring(1) : name);
            if (prefix.isEmpty() && !binding.isQueryable(path)) {
                continue; // the compiler answers unknown-field, whatever the schema says
            }
            if (!(deref(root, member.getValue().has("then") ? member.getValue().get("then") : member.getValue()) instanceof ObjectNode constraint)
                    || !(constraint.get("properties") instanceof ObjectNode operators)) {
                continue;
            }
            Set<String> no = binding.declinedOperators(path);
            for (String op : no) {
                if (operators.remove(op) != null) {
                    declined.add(op);
                }
            }
            for (String quantifier : List.of("$some", "$every")) {
                JsonNode element = operators.has(quantifier) ? deref(root, operators.get(quantifier)) : null;
                if (element != null && element.path("properties").propertyNames().stream().anyMatch(n -> !n.startsWith("$") || n.startsWith("$$"))) {
                    constraints(root, element, path, binding, declined);
                }
            }
        }
    }

    private static JsonNode deref(JsonNode root, JsonNode schema) {
        JsonNode ref = schema.get("$ref");
        return ref != null && ref.asString().startsWith("#/$defs/") ? root.path("$defs").get(ref.asString().substring("#/$defs/".length())) : schema;
    }

    private static void remove(ArrayNode operators, Set<String> no, Set<String> declined) {
        for (int i = operators.size() - 1; i >= 0; i--) {
            if (no.contains(operators.get(i).asString())) {
                declined.add(operators.get(i).asString());
                operators.remove(i);
            }
        }
    }

    /** Configures a {@link SearchResource}. */
    public static final class Builder<T> {
        private final String name;
        private final JpaBinding.Builder<T> bindingBuilder;
        private JsonNode filterSchema;
        private JsonNode capabilities;
        private JsonNode resourceSchema;
        private FilterSchemaOptions generatorOptions = FilterSchemaOptions.defaults();
        private Limits limits;
        private String filterMember = "filter";
        private String endpoint;
        private List<String> responseFields;

        private Builder(String name, Class<T> entityType) {
            this.name = Objects.requireNonNull(name, "name");
            this.bindingBuilder = JpaBinding.builder(Objects.requireNonNull(entityType, "entityType"));
        }

        /** Adds to the binding: fields, renamed fields, a document attribute. */
        public Builder<T> binding(Consumer<JpaBinding.Builder<T>> customizer) {
            customizer.accept(bindingBuilder);
            return this;
        }

        /**
         * The resource's own JSON Schema, from which the filter schema and capability document are
         * generated, as {@code npx @open-predicate/open-predicate} would. A filter schema or
         * capability document given explicitly takes precedence.
         */
        public Builder<T> resourceSchema(JsonNode resourceSchema, FilterSchemaOptions options) {
            this.resourceSchema = resourceSchema;
            this.generatorOptions = Objects.requireNonNull(options, "options");
            return this;
        }

        public Builder<T> resourceSchema(JsonNode resourceSchema) {
            return resourceSchema(resourceSchema, FilterSchemaOptions.defaults());
        }

        public Builder<T> resourceSchema(Resource resourceSchema) {
            return resourceSchema(read(resourceSchema));
        }

        /** The resource's generated filter schema. Without one, only the grammar is checked. */
        public Builder<T> filterSchema(JsonNode filterSchema) {
            this.filterSchema = filterSchema;
            return this;
        }

        public Builder<T> filterSchema(Resource filterSchema) {
            return filterSchema(read(filterSchema));
        }

        /** The §2.2 capability document; its limits are enforced, and the endpoint publishes it. */
        public Builder<T> capabilities(JsonNode capabilities) {
            this.capabilities = capabilities;
            return this;
        }

        public Builder<T> capabilities(Resource capabilities) {
            return capabilities(read(capabilities));
        }

        /** §7 limits that override the capability document's. */
        public Builder<T> limits(Limits limits) {
            this.limits = limits;
            return this;
        }

        public Builder<T> filterMember(String filterMember) {
            this.filterMember = Objects.requireNonNull(filterMember, "filterMember");
            return this;
        }

        /**
         * Serves {@code POST path} for this resource, and, for {@code /pets/search}, its capability
         * document at {@code GET /pets/capabilities} and its filter schema at {@code GET
         * /pets/filter-schema}: the collection's path, which is {@code path} without a trailing
         * {@code /search}, with {@code /capabilities} appended (§2.2).
         */
        public Builder<T> endpoint(String path) {
            this.endpoint = path;
            return this;
        }

        public Builder<T> responseFields(List<String> responseFields) {
            this.responseFields = responseFields;
            return this;
        }

        public SearchResource<T> build() {
            return new SearchResource<>(this);
        }

        private static JsonNode read(Resource resource) {
            if (resource == null) {
                return null;
            }
            try (InputStream in = resource.getInputStream()) {
                return StrictJson.parse(in.readAllBytes());
            } catch (IOException error) {
                throw new UncheckedIOException("cannot read " + resource, error);
            }
        }
    }
}

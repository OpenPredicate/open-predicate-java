package tech.openpredicate.spring.boot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.io.Resource;

/**
 * Search resources declared in configuration.
 *
 * <pre>
 * openpredicate:
 *   resources:
 *     pets:
 *       entity: com.example.Pet
 *       fields: [name, status, born, microchip, tags, shelter.*, vaccinations]   # vaccinations exposes its elements' members
 *       exclude: [vaccinations.vetNotes]   # kept private: vaccinations then declines $some, $eq and the like
 *       attributes:
 *         "[city]": shelter.city        # a filter path mapped to another attribute
 *       absent-when-null: [born, vaccinations.boosterDue]   # NULL means the record has no such member
 *       presence:
 *         "[microchip]": microchipRecorded            # a boolean beside it says whether it has one
 *       resource-schema: classpath:pet.schema.json   # generates the filter schema and capabilities
 *       endpoint:
 *         path: /pets/search            # opt-in: no path, no endpoint
 * </pre>
 */
@ConfigurationProperties("openpredicate")
public class OpenPredicateProperties {

    private Map<String, ResourceProperties> resources = new LinkedHashMap<>();

    public Map<String, ResourceProperties> getResources() {
        return resources;
    }

    public void setResources(Map<String, ResourceProperties> resources) {
        this.resources = resources;
    }

    public static class ResourceProperties {

        /** The JPA entity the resource searches. */
        private Class<?> entity;

        /**
         * Filter paths that are entity attribute paths of the same name. A path ending in .* exposes a
         * subtree. A collection exposes its elements' members inside a quantifier (§3.5): with
         * vaccinations, a filter may write {"vaccinations": {"$some": {"vaccine": "rabies"}}}.
         */
        private List<String> fields = new ArrayList<>();

        /**
         * Paths kept private where a field ending in .* or a collection would expose them (§3.5). An
         * array or object holding one declines $some, $every, $hasAll, $eq, $ne, $in and $nin.
         */
        private List<String> exclude = new ArrayList<>();

        /** Filter paths mapped to differently named attribute paths. */
        private Map<String, String> attributes = new LinkedHashMap<>();

        /**
         * Attributes (basic, embeddable or association) whose NULL means the record has no such member
         * (§4.2). Otherwise NULL is null, and $exists is declined on the attribute, which cannot tell
         * the two apart.
         */
        private List<String> absentWhenNull = new ArrayList<>();

        /** Basic attributes mapped to a Boolean attribute beside them that is true when the record has the member (§4.2). */
        private Map<String, String> presence = new LinkedHashMap<>();

        /** A jsonb attribute holding a JSON document, for paths that are not entity attributes. */
        private String document;

        /** The resource's JSON Schema, to generate the filter schema and capability document from. */
        private Resource resourceSchema;

        /** The resource's generated filter schema, if it is generated ahead of time. */
        private Resource filterSchema;

        /** The resource's §2.2 capability document. */
        private Resource capabilities;

        /** The member of the request body that holds the filter. */
        private String filterMember = "filter";

        private Integer maxDepth;
        private Integer maxClauses;
        private Integer maxSetLength;

        private Endpoint endpoint = new Endpoint();

        public Class<?> getEntity() {
            return entity;
        }

        public void setEntity(Class<?> entity) {
            this.entity = entity;
        }

        public List<String> getFields() {
            return fields;
        }

        public void setFields(List<String> fields) {
            this.fields = fields;
        }

        public List<String> getExclude() {
            return exclude;
        }

        public void setExclude(List<String> exclude) {
            this.exclude = exclude;
        }

        public Map<String, String> getAttributes() {
            return attributes;
        }

        public void setAttributes(Map<String, String> attributes) {
            this.attributes = attributes;
        }

        public List<String> getAbsentWhenNull() {
            return absentWhenNull;
        }

        public void setAbsentWhenNull(List<String> absentWhenNull) {
            this.absentWhenNull = absentWhenNull;
        }

        public Map<String, String> getPresence() {
            return presence;
        }

        public void setPresence(Map<String, String> presence) {
            this.presence = presence;
        }

        public String getDocument() {
            return document;
        }

        public void setDocument(String document) {
            this.document = document;
        }

        public Resource getResourceSchema() {
            return resourceSchema;
        }

        public void setResourceSchema(Resource resourceSchema) {
            this.resourceSchema = resourceSchema;
        }

        public Resource getFilterSchema() {
            return filterSchema;
        }

        public void setFilterSchema(Resource filterSchema) {
            this.filterSchema = filterSchema;
        }

        public Resource getCapabilities() {
            return capabilities;
        }

        public void setCapabilities(Resource capabilities) {
            this.capabilities = capabilities;
        }

        public String getFilterMember() {
            return filterMember;
        }

        public void setFilterMember(String filterMember) {
            this.filterMember = filterMember;
        }

        public Integer getMaxDepth() {
            return maxDepth;
        }

        public void setMaxDepth(Integer maxDepth) {
            this.maxDepth = maxDepth;
        }

        public Integer getMaxClauses() {
            return maxClauses;
        }

        public void setMaxClauses(Integer maxClauses) {
            this.maxClauses = maxClauses;
        }

        public Integer getMaxSetLength() {
            return maxSetLength;
        }

        public void setMaxSetLength(Integer maxSetLength) {
            this.maxSetLength = maxSetLength;
        }

        public Endpoint getEndpoint() {
            return endpoint;
        }

        public void setEndpoint(Endpoint endpoint) {
            this.endpoint = endpoint;
        }
    }

    public static class Endpoint {

        /** The search endpoint's path. Unset, the resource has no endpoint. */
        private String path;

        /** The members each record carries in a response. Default: id and the allowlisted fields. */
        private List<String> responseFields;

        public String getPath() {
            return path;
        }

        public void setPath(String path) {
            this.path = path;
        }

        public List<String> getResponseFields() {
            return responseFields;
        }

        public void setResponseFields(List<String> responseFields) {
            this.responseFields = responseFields;
        }
    }
}

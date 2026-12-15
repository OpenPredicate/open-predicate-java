package tech.openpredicate.spring.boot.web;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.WebRequest;
import tech.openpredicate.Condition;
import tech.openpredicate.Problem;
import tech.openpredicate.spring.boot.SearchResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The opt-in search endpoint for one resource: {@code POST path} with {@code {"filter": …}} and
 * Spring Data's {@code page}, {@code size} and {@code sort} parameters, plus the resource's
 * capability document and filter schema.
 *
 * <p>SPEC.md §2.2 puts the capability document at the collection's path with {@code /capabilities}
 * appended. The collection is the endpoint path without a trailing {@code /search}: {@code
 * /pets/capabilities} for {@code POST /pets/search}. The filter schema sits beside it at {@code
 * /pets/filter-schema}. Both are also still served under the endpoint path, where 0.1.0 put them.
 * The document carries an ETag and answers a matching {@code If-None-Match} with 304. Every search
 * response, a 400 included, links to it with {@code rel="describedby"}.
 */
public final class SearchEndpoint<T> {

    private final SearchResource<T> resource;
    private final JpaSpecificationExecutor<T> repository;
    private final TransactionTemplate transactions;
    private final JsonMapper mapper;
    private final String path;
    private final String collection;
    private final JsonNode document;
    private final String etag;

    public SearchEndpoint(SearchResource<T> resource, JpaSpecificationExecutor<T> repository,
            TransactionTemplate transactions, JsonMapper mapper) {
        this.resource = resource;
        this.repository = repository;
        this.transactions = transactions;
        this.mapper = mapper;
        this.path = resource.endpoint().orElseThrow();
        this.collection = collectionOf(path);
        this.document = resource.capabilities().map(c -> {
            ObjectNode out = (ObjectNode) c.deepCopy();
            if (resource.filterSchema().isPresent()) {
                out.put("filterSchema", filterSchemaPath());
            }
            return (JsonNode) out;
        }).orElse(null);
        this.etag = document == null ? null : etagOf(mapper.writeValueAsString(document));
    }

    /** The collection a search endpoint searches: its path without a trailing {@code /search} (§2.2). */
    public static String collectionOf(String endpoint) {
        String trimmed = endpoint.length() > 1 && endpoint.endsWith("/") ? endpoint.substring(0, endpoint.length() - 1) : endpoint;
        if (trimmed.endsWith("/search")) {
            return trimmed.substring(0, trimmed.length() - "/search".length());
        }
        return trimmed.equals("/") ? "" : trimmed;
    }

    /** Where §2.2 puts the capability document: {@code GET {collection}/capabilities}. */
    public String capabilitiesPath() {
        return collection + "/capabilities";
    }

    /** The filter schema, beside the capability document. */
    public String filterSchemaPath() {
        return collection + "/filter-schema";
    }

    /** The paths 0.1.0 served the two documents at, still served while 0.x lasts. */
    public List<String> legacyPaths() {
        return path.equals(collection) ? List.of() : List.of(path + "/capabilities", path + "/filter-schema");
    }

    private static String etagOf(String body) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8));
            return "\"" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest).substring(0, 27) + "\"";
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private String describedBy() {
        return "<" + capabilitiesPath() + ">; rel=\"describedby\"";
    }

    public ResponseEntity<?> search(HttpServletRequest request, Pageable pageable) {
        try {
            return found(request, pageable);
        } catch (Problem problem) {
            // Answered here rather than by the advice, so that the 400 carries the link too (§2.2):
            // a client told a value is outside a field's domain is the one that needs the document.
            ResponseEntity.BodyBuilder response = ResponseEntity.badRequest().contentType(MediaType.APPLICATION_PROBLEM_JSON);
            if (document != null) {
                response.header(HttpHeaders.LINK, describedBy());
            }
            return response.body(OpenPredicateProblemHandler.toProblemDetail(problem));
        }
    }

    private ResponseEntity<Map<String, Object>> found(HttpServletRequest request, Pageable pageable) {
        Specification<T> filter = FilterRequests.specification(request, resource);
        Pageable page = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort(pageable.getSort()));
        Map<String, Object> body = transactions.execute(status -> {
            Page<T> found = repository.findAll(filter, page);
            List<JsonNode> data = new ArrayList<>();
            for (T record : found.getContent()) {
                data.add(project(mapper.valueToTree(record)));
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("data", data);
            out.put("page", Map.of("number", found.getNumber(), "size", found.getSize(),
                    "totalElements", found.getTotalElements(), "totalPages", found.getTotalPages()));
            return out;
        });
        ResponseEntity.BodyBuilder response = ResponseEntity.ok();
        if (document != null) {
            response.header(HttpHeaders.LINK, describedBy());
        }
        return response.body(body);
    }

    public ResponseEntity<JsonNode> capabilities(WebRequest request) {
        if (document == null) {
            return ResponseEntity.notFound().build();
        }
        if (request.checkNotModified(etag)) {
            return null; // 304, with the ETag
        }
        return ResponseEntity.ok().eTag(etag).cacheControl(CacheControl.noCache())
                .contentType(MediaType.APPLICATION_JSON).body(document);
    }

    public ResponseEntity<JsonNode> filterSchema() {
        return resource.filterSchema().map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * Sorting is limited to the binding's plain fields: sorting by any other attribute would let a
     * client learn about a value it may not filter on, one comparison at a time. A field it cannot
     * sort by is {@code unknown-field}. The {@code sort} parameter is not in the request body, so
     * there is no JSON Pointer to it: the problem names the {@code parameter} instead, and lists
     * the fields it can sort by as {@code queryableFields}.
     */
    private Sort sort(Sort requested) {
        List<Sort.Order> orders = new ArrayList<>();
        for (Sort.Order order : requested) {
            String attribute = resource.binding().attributePath(order.getProperty()).orElseThrow(() -> new Problem(
                    Condition.UNKNOWN_FIELD, "\"" + order.getProperty() + "\" is not a sortable field.", null,
                    Map.of("parameter", "sort", "queryableFields", List.copyOf(resource.binding().sortableFields()))));
            orders.add(order.withProperty(attribute));
        }
        return Sort.by(orders);
    }

    private JsonNode project(JsonNode record) {
        if (!record.isObject()) {
            return record;
        }
        resource.binding().omitAbsent(record); // what the filter saw (§4.2)
        ObjectNode out = mapper.createObjectNode();
        for (String field : resource.responseFields()) {
            JsonNode value = record.get(field);
            if (value != null) {
                out.set(field, value);
            }
        }
        return out;
    }
}

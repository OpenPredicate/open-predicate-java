package tech.openpredicate.spring.boot.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;
import tech.openpredicate.Condition;
import tech.openpredicate.Problem;
import tech.openpredicate.spring.boot.SearchResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The opt-in search endpoint for one resource: {@code POST path} with {@code {"filter": …}} and
 * Spring Data's {@code page}, {@code size} and {@code sort} parameters, plus the resource's
 * capability document and filter schema at {@code path/capabilities} and {@code path/filter-schema}.
 */
public final class SearchEndpoint<T> {

    private final SearchResource<T> resource;
    private final JpaSpecificationExecutor<T> repository;
    private final TransactionTemplate transactions;
    private final JsonMapper mapper;
    private final String path;

    public SearchEndpoint(SearchResource<T> resource, JpaSpecificationExecutor<T> repository,
            TransactionTemplate transactions, JsonMapper mapper) {
        this.resource = resource;
        this.repository = repository;
        this.transactions = transactions;
        this.mapper = mapper;
        this.path = resource.endpoint().orElseThrow();
    }

    public ResponseEntity<Map<String, Object>> search(HttpServletRequest request, Pageable pageable) {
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
        if (resource.capabilities().isPresent()) {
            response.header(HttpHeaders.LINK, "<" + path + "/capabilities>; rel=\"describedby\"");
        }
        return response.body(body);
    }

    public ResponseEntity<JsonNode> capabilities() {
        return resource.capabilities().map(c -> {
            ObjectNode out = (ObjectNode) c.deepCopy();
            if (resource.filterSchema().isPresent()) {
                out.put("filterSchema", path + "/filter-schema");
            }
            return ResponseEntity.ok((JsonNode) out);
        }).orElseGet(() -> ResponseEntity.notFound().build());
    }

    public ResponseEntity<JsonNode> filterSchema() {
        return resource.filterSchema().map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * Sorting is limited to the binding's plain fields: sorting by any other attribute would let a
     * client learn about a value it may not filter on, one comparison at a time.
     */
    private Sort sort(Sort requested) {
        List<Sort.Order> orders = new ArrayList<>();
        for (Sort.Order order : requested) {
            String attribute = resource.binding().attributePath(order.getProperty()).orElseThrow(() -> new Problem(
                    Condition.UNKNOWN_FIELD, "\"" + order.getProperty() + "\" is not a sortable field.", "",
                    Map.of("queryableFields", List.copyOf(resource.binding().fields()))));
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

package tech.openpredicate.spring.boot.web;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.springframework.data.jpa.domain.Specification;
import tech.openpredicate.Condition;
import tech.openpredicate.Problem;
import tech.openpredicate.StrictJson;
import tech.openpredicate.jpa.OpenPredicateSpecifications;
import tech.openpredicate.jpa.Options;
import tech.openpredicate.spring.boot.SearchResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

/**
 * From a request body to a {@link Specification}: read strictly (§2.3), validate (the grammar, the
 * §7 limits, the filter schema, the §5.5 escapes), and compile with the resource's binding. Every
 * rejection is a {@link Problem}.
 */
public final class FilterRequests {

    private static final String BODY = FilterRequests.class.getName() + ".body";

    private FilterRequests() {}

    /** The request body, parsed once and kept on the request. An empty body is {@code {}}. */
    public static JsonNode body(HttpServletRequest request) {
        Object cached = request.getAttribute(BODY);
        if (cached instanceof JsonNode node) {
            return node;
        }
        byte[] bytes;
        try {
            bytes = request.getInputStream().readAllBytes();
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        JsonNode body = bytes.length == 0 ? JsonNodeFactory.instance.objectNode() : StrictJson.parse(bytes);
        request.setAttribute(BODY, body);
        return body;
    }

    /**
     * The filter in {@code body}, its {@code filterMember}; {@code null} when there is none. An
     * empty filter, {@code {}}, is not "no filter": the grammar rejects it as malformed.
     */
    public static JsonNode filter(JsonNode body, SearchResource<?> resource) {
        if (!body.isObject()) {
            throw new Problem(Condition.MALFORMED_QUERY, "The request body must be a JSON object.", "");
        }
        JsonNode filter = body.get(resource.filterMember());
        return filter == null || filter.isNull() ? null : filter;
    }

    /** The request's filter as a specification; unrestricted when the body carries no filter. */
    public static <T> Specification<T> specification(HttpServletRequest request, SearchResource<T> resource) {
        JsonNode filter = filter(body(request), resource);
        if (filter == null) {
            return Specification.unrestricted();
        }
        resource.validator().check(filter);
        Options options = Options.builder().pointerPrefix("/" + resource.filterMember()).build();
        return OpenPredicateSpecifications.compile(filter, resource.binding(), options);
    }
}

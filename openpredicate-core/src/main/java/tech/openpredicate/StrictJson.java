package tech.openpredicate;

import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reading a request body, so that the filter that is validated is the filter that runs.
 *
 * <p>SPEC.md §2.3 requires a repeated member name to be rejected. A parser that keeps the last
 * occurrence would validate {@code {"$gt": 1}} from {@code {"$gt": 9, "$gt": 1}} while a component
 * that keeps the first ran {@code {"$gt": 9}}. {@code NaN}, {@code Infinity} and trailing content
 * are rejected too, and numbers keep their precision.
 */
public final class StrictJson {

    /** The mapper {@link #parse} uses, for callers that read the body themselves. */
    public static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private StrictJson() {}

    public static JsonNode parse(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (JacksonException error) {
            throw problem(error);
        }
    }

    public static JsonNode parse(byte[] bytes) {
        try {
            return MAPPER.readTree(bytes);
        } catch (JacksonException error) {
            throw problem(error);
        }
    }

    private static Problem problem(JacksonException error) {
        String message = error.getOriginalMessage();
        JsonParser parser = error instanceof StreamReadException read ? read.processor() : null;
        if (parser != null && message.startsWith("Duplicate Object property")) {
            String pointer = parser.streamReadContext().pathAsPointer().toString();
            String name = message.substring(message.indexOf('"') + 1, message.lastIndexOf('"'));
            return new Problem(Condition.MALFORMED_QUERY, "The member \"" + name + "\" appears twice.", pointer);
        }
        return new Problem(Condition.MALFORMED_QUERY, "The body is not JSON: " + message, "");
    }
}

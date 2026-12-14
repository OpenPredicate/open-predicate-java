package tech.openpredicate;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import tools.jackson.databind.JsonNode;

/** The published OpenPredicate grammar this library implements. */
public final class Grammar {

    /** The grammar version, the {@code v…} of the schema's {@code $id}. */
    public static final String VERSION = "0.8.0";

    private static final JsonNode SCHEMA = load();

    private Grammar() {}

    /** The published schema, at {@code https://openpredicate.tech/schema/v0.8.0/open-predicate-schema.json}. */
    public static JsonNode schema() {
        return SCHEMA.deepCopy();
    }

    static JsonNode shared() {
        return SCHEMA;
    }

    private static JsonNode load() {
        try (InputStream in = Grammar.class.getResourceAsStream("open-predicate-schema.json")) {
            return StrictJson.MAPPER.readTree(in);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }
}

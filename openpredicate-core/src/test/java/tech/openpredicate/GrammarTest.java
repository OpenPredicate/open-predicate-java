package tech.openpredicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GrammarTest {

    @Test
    void theShippedGrammarIsTheSpecifications() {
        assertEquals(Spec.json("open-predicate-schema.json"), Grammar.schema());
    }

    @Test
    void theGrammarVersionIsTheOneInTheId() {
        assertTrue(Grammar.schema().get("$id").asString().contains("/v" + Grammar.VERSION + "/"));
    }
}

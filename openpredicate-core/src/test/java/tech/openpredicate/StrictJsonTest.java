package tech.openpredicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class StrictJsonTest {

    private static String pointerOf(String text) {
        Problem problem = assertThrows(Problem.class, () -> StrictJson.parse(text));
        assertEquals(Condition.MALFORMED_QUERY, problem.condition());
        return problem.pointer();
    }

    @Test
    void parsesWhatJsonParses() {
        assertEquals("{\"a\":[1,\"x,]}\",{}],\"b\":{\"c\":null}}", StrictJson.parse("{\"a\": [1, \"x,]}\", {}], \"b\": {\"c\": null}}").toString());
    }

    @Test
    void aRepeatedMemberIsRejectedWhereItRepeats() {
        // SPEC.md §2.3
        assertEquals("/filter/weightKg/$gt", pointerOf("{\"filter\": {\"weightKg\": {\"$gt\": 1, \"$gt\": 9}}}"));
        assertEquals("/filter/$or/1/b", pointerOf("{\"filter\": {\"$or\": [{\"a\": 1}, {\"b\": 1, \"b\": 2}]}}"));
        assertEquals("/a~1b", pointerOf("{\"a/b\": 1, \"a/b\": 2}"));
    }

    @Test
    void theSameNameInDifferentObjectsIsFine() {
        assertEquals("{\"a\":{\"x\":1},\"b\":{\"x\":2}}", StrictJson.parse("{\"a\": {\"x\": 1}, \"b\": {\"x\": 2}}").toString());
    }

    @Test
    void textThatIsNotJsonIsMalformed() {
        assertEquals("", pointerOf("{nope"));
        assertEquals("", pointerOf("{\"a\": NaN}"));
        assertEquals("", pointerOf("{\"a\": 1} {\"b\": 2}"));
    }

    @Test
    void numbersKeepTheirPrecision() {
        assertEquals("0.1000000000000000055511151231257827", StrictJson.parse("{\"a\": 0.1000000000000000055511151231257827}").get("a").decimalValue().toPlainString());
    }
}

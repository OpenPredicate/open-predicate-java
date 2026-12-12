package tech.openpredicate.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static tech.openpredicate.schema.Schemas.json;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.node.JsonNodeFactory;

/** The JavaScript semantics the port reproduces. Expected values are Node's own output. */
class JsTest {

    private static final JsonNodeFactory F = JsonNodeFactory.instance;

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "0|0", "-0.0|0", "1e21|1e+21", "1e-7|1e-7", "123e-20|1.23e-18", "0.1|0.1", "100|100", "1.5e300|1.5e+300",
        "18446744073709551616|18446744073709552000", "0.000001|0.000001", "1e20|100000000000000000000", "-1.5|-1.5",
        "4.9e-324|5e-324", "1.7976931348623157e308|1.7976931348623157e+308", "0.30000000000000004|0.30000000000000004",
        "0.3333333333333333|0.3333333333333333", "123456789012345678901234567890|1.2345678901234568e+29",
        "9007199254740993|9007199254740992",
    })
    void numbersPrintAsJavaScriptPrintsThem(String literal, String expected) {
        assertEquals(expected, Js.stringify(json(literal), false));
    }

    @Test
    void integerLikeKeysComeFirstInAscendingOrder() {
        assertEquals("{\"2\":1,\"10\":1,\"4294967294\":1,\"b\":1,\"a\":1,\"01\":1,\"4294967295\":1}",
                Js.stringify(json("{\"b\":1,\"2\":1,\"10\":1,\"a\":1,\"01\":1,\"4294967295\":1,\"4294967294\":1}"), false));
    }

    @Test
    void stringsEscapeAsJsonStringifyEscapesThem() {
        String s = "\u0001\u2028\ud800\"\\\n\t\b\f\r\u007f\ud83d\ude00\udc00";
        assertEquals("\"\\u0001\u2028\\ud800\\\"\\\\\\n\\t\\b\\f\\r\u007f\ud83d\ude00\\udc00\"", Js.stringify(F.stringNode(s), false));
    }

    @Test
    void prettyPrintingMatchesJsonStringifyWithTwoSpaces() {
        assertEquals("{\n  \"a\": [\n    1,\n    {}\n  ],\n  \"b\": []\n}", Js.stringify(json("{\"a\": [1, {}], \"b\": []}"), true));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "'\"  0x10 \"'|16", "'\"\"'|0", "'\"1e3\"'|1000", "'\"+.5\"'|0.5", "'\"0b101\"'|5", "'\"0o17\"'|15", "'\"1.\"'|1",
        "'\"\\u00a01\\ufeff\"'|1", "true|1", "null|0", "[3]|3", "[]|0",
    })
    void toNumberCoercesAsNumberDoes(String literal, double expected) {
        assertEquals(expected, Js.toNumber(json(literal)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"abc\"", "\"1_0\"", "\"-0x10\"", "[1,2]", "{}"})
    void toNumberIsNaNWhereNumberIs(String literal) {
        assertTrue(Double.isNaN(Js.toNumber(json(literal))));
    }

    @Test
    void stringCoercesAsATemplateLiteralDoes() {
        assertEquals("1,,two,3,4", Js.string(json("[1, null, \"two\", [3, 4]]")));
        assertEquals("12.5", Js.string(json("12.5")));
        assertEquals("[object Object]", Js.string(json("{}")));
        assertEquals("undefined", Js.string(null));
    }

    @Test
    void decodeUriComponentDecodesUtf8AndRefusesMalformedEscapes() {
        assertEquals("%", Js.decodeUriComponent("%25"));
        assertEquals("€", Js.decodeUriComponent("%E2%82%AC"));
        assertEquals("a/b", Js.decodeUriComponent("a%2Fb"));
        for (String bad : List.of("%E0%A4%A", "%C0%80", "%ED%A0%80", "%", "%zz")) {
            assertThrows(IllegalArgumentException.class, () -> Js.decodeUriComponent(bad), bad);
        }
    }

    @Test
    void entriesSeeArraysAndStringsAsIndexedObjects() {
        assertEquals(List.of("0", "1"), Js.entries(json("[true, false]")).stream().map(java.util.Map.Entry::getKey).toList());
        assertEquals("b", Js.entries(F.stringNode("ab")).get(1).getValue().stringValue());
        assertEquals(List.of(), Js.entries(json("5")));
    }
}

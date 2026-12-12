package tech.openpredicate.schema;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.BooleanNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The parts of JavaScript's value semantics the generator's output depends on, over Jackson trees.
 *
 * <p>A Java {@code null} stands for {@code undefined} and a {@link tools.jackson.databind.node.NullNode}
 * for {@code null}. Only what {@code tools/generate-filter-schema.mjs} observably relies on is
 * modelled: truthiness, property order (integer-like keys first), {@code Object.entries},
 * {@code String(x)}, {@code Number(x)}, {@code decodeURIComponent} and {@code JSON.stringify}.
 */
final class Js {

    static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    /** The members every object inherits from {@code Object.prototype}, which {@code in} sees. */
    static final Set<String> OBJECT_PROTOTYPE = Set.of(
            "constructor", "hasOwnProperty", "isPrototypeOf", "propertyIsEnumerable", "toLocaleString",
            "toString", "valueOf", "__proto__", "__defineGetter__", "__defineSetter__", "__lookupGetter__",
            "__lookupSetter__");

    private static final Pattern DECIMAL = Pattern.compile(
            "[+-]?(?:Infinity|(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?)");
    private static final Pattern RADIX = Pattern.compile("0([xX][0-9a-fA-F]+|[oO][0-7]+|[bB][01]+)");

    private Js() {}

    /** {@code x === undefined || x === null}. */
    static boolean nullish(JsonNode node) {
        return node == null || node.isNull();
    }

    /** {@code Boolean(x)}. */
    static boolean truthy(JsonNode node) {
        if (nullish(node)) {
            return false;
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        if (node.isNumber()) {
            double d = node.doubleValue();
            return d != 0 && !Double.isNaN(d);
        }
        if (node.isString()) {
            return !node.stringValue().isEmpty();
        }
        return true;
    }

    /** {@code typeof x === "object" && x !== null}: an object or an array. */
    static boolean isObject(JsonNode node) {
        return node != null && (node.isObject() || node.isArray());
    }

    /** {@code x.key} where it matters: an object's own member; anything else has none. */
    static JsonNode get(JsonNode node, String key) {
        return node instanceof ObjectNode ? node.get(key) : null;
    }

    static boolean isString(JsonNode node, String value) {
        return node != null && node.isString() && node.stringValue().equals(value);
    }

    /**
     * {@code node[key]} as a JSON Pointer walk performs it, including the members a JSON value
     * inherits. An inherited method is stood in for by {@code true}: a truthy non-object, which is
     * how the generator treats a function.
     */
    static JsonNode member(JsonNode node, String key) {
        if (node instanceof ObjectNode && node.has(key)) {
            return node.get(key);
        }
        if ((node.isArray() || node.isString()) && (isArrayIndex(key) || key.equals("length"))) {
            int size = node.isArray() ? node.size() : node.stringValue().length();
            if (key.equals("length")) {
                return NODES.numberNode(size);
            }
            long index = Long.parseLong(key);
            if (index >= size) {
                return null;
            }
            return node.isArray() ? node.get((int) index) : NODES.stringNode(String.valueOf(node.stringValue().charAt((int) index)));
        }
        if (key.equals("__proto__")) {
            return node.isArray() ? NODES.arrayNode() : NODES.objectNode();
        }
        return OBJECT_PROTOTYPE.contains(key) ? BooleanNode.TRUE : null;
    }

    /** Whether {@code key} is an array index, which JavaScript orders before every other key. */
    static boolean isArrayIndex(String key) {
        int n = key.length();
        if (n == 0 || n > 10 || (n > 1 && key.charAt(0) == '0')) {
            return false;
        }
        for (int i = 0; i < n; i++) {
            char c = key.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return Long.parseLong(key) < 4294967295L;
    }

    /** {@code Object.entries(x)}: own enumerable members, in JavaScript's property order. */
    static List<Map.Entry<String, JsonNode>> entries(JsonNode node) {
        List<Map.Entry<String, JsonNode>> out = new ArrayList<>();
        if (node instanceof ObjectNode) {
            List<Map.Entry<String, JsonNode>> indices = new ArrayList<>();
            for (Map.Entry<String, JsonNode> e : node.properties()) {
                (isArrayIndex(e.getKey()) ? indices : out).add(e);
            }
            indices.sort(Comparator.comparingLong(e -> Long.parseLong(e.getKey())));
            indices.addAll(out);
            return indices;
        }
        if (node != null && node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                out.add(new AbstractMap.SimpleImmutableEntry<>(String.valueOf(i), node.get(i)));
            }
        } else if (node != null && node.isString()) {
            String s = node.stringValue();
            for (int i = 0; i < s.length(); i++) {
                out.add(new AbstractMap.SimpleImmutableEntry<>(String.valueOf(i), NODES.stringNode(String.valueOf(s.charAt(i)))));
            }
        }
        return out;
    }

    /** {@code [...x]}, {@code new Set(x)}: an array's elements or a string's code points. */
    static List<JsonNode> iterate(JsonNode node) {
        List<JsonNode> out = new ArrayList<>();
        if (node != null && node.isArray()) {
            node.forEach(out::add);
        } else if (node != null && node.isString()) {
            node.stringValue().codePoints().forEach(cp -> out.add(NODES.stringNode(Character.toString(cp))));
        } else {
            throw new IllegalArgumentException(stringify(node, false) + " is not iterable");
        }
        return out;
    }

    /** {@code typeof} as the generator distinguishes it, with {@code null} and arrays told apart. */
    static String typeName(JsonNode node) {
        if (node.isNull()) {
            return "null";
        }
        if (node.isArray()) {
            return "array";
        }
        if (node.isObject()) {
            return "object";
        }
        if (node.isNumber()) {
            return "number";
        }
        return node.isBoolean() ? "boolean" : "string";
    }

    /** {@code String(x)}, as a template literal applies it. */
    static String string(JsonNode node) {
        if (node == null) {
            return "undefined";
        }
        if (node.isNull()) {
            return "null";
        }
        if (node.isString()) {
            return node.stringValue();
        }
        if (node.isNumber()) {
            return number(node.doubleValue());
        }
        if (node.isBoolean()) {
            return String.valueOf(node.booleanValue());
        }
        if (node.isArray()) {
            List<String> parts = new ArrayList<>();
            node.forEach(e -> parts.add(nullish(e) ? "" : string(e)));
            return String.join(",", parts);
        }
        return "[object Object]";
    }

    /** {@code Number(x)}. */
    static double toNumber(JsonNode node) {
        if (node == null) {
            return Double.NaN;
        }
        if (node.isNull()) {
            return 0;
        }
        if (node.isNumber()) {
            return node.doubleValue();
        }
        if (node.isBoolean()) {
            return node.booleanValue() ? 1 : 0;
        }
        if (node.isObject()) {
            return Double.NaN;
        }
        String s = trim(node.isArray() ? string(node) : node.stringValue());
        if (s.isEmpty()) {
            return 0;
        }
        if (RADIX.matcher(s).matches()) {
            char kind = Character.toLowerCase(s.charAt(1));
            int radix = kind == 'x' ? 16 : kind == 'o' ? 8 : 2;
            return new java.math.BigInteger(s.substring(2), radix).doubleValue();
        }
        if (!DECIMAL.matcher(s).matches()) {
            return Double.NaN;
        }
        if (s.endsWith("Infinity")) {
            return s.startsWith("-") ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
        }
        return new BigDecimal(s).doubleValue();
    }

    /** {@code Number.isInteger(x)}: a number, finite, with no fractional part. */
    static boolean isInteger(JsonNode node) {
        if (node == null || !node.isNumber()) {
            return false;
        }
        double d = node.doubleValue();
        return !Double.isInfinite(d) && !Double.isNaN(d) && Math.floor(d) == d;
    }

    /** {@code String.prototype.trim()}, with JavaScript's whitespace. */
    static String trim(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && whitespace(s.charAt(start))) {
            start++;
        }
        while (end > start && whitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(start, end);
    }

    private static boolean whitespace(char c) {
        return c == '\t' || c == '\n' || c == 0x0B || c == '\f' || c == '\r' || c == ' ' || c == 0xA0
                || c == 0x1680 || (c >= 0x2000 && c <= 0x200A) || c == 0x2028 || c == 0x2029 || c == 0x202F
                || c == 0x205F || c == 0x3000 || c == 0xFEFF;
    }

    /** {@code Number.prototype.toString()}: the shortest digits that round-trip, laid out as ECMA-262 does. */
    static String number(double d) {
        if (Double.isNaN(d)) {
            return "NaN";
        }
        if (Double.isInfinite(d)) {
            return d > 0 ? "Infinity" : "-Infinity";
        }
        if (d == 0) {
            return "0";
        }
        if (d < 0) {
            return "-" + number(-d);
        }
        BigDecimal exact = new BigDecimal(d);
        BigDecimal shortest = exact;
        for (int precision = 1; precision <= 17; precision++) {
            BigDecimal rounded = exact.round(new MathContext(precision, RoundingMode.HALF_EVEN));
            if (rounded.doubleValue() == d) {
                shortest = rounded;
                break;
            }
        }
        shortest = shortest.stripTrailingZeros();
        String s = shortest.unscaledValue().toString();
        int k = s.length();
        int n = k - shortest.scale();
        if (k <= n && n <= 21) {
            return s + "0".repeat(n - k);
        }
        if (0 < n && n <= 21) {
            return s.substring(0, n) + "." + s.substring(n);
        }
        if (-6 < n && n <= 0) {
            return "0." + "0".repeat(-n) + s;
        }
        int e = n - 1;
        String exponent = "e" + (e < 0 ? "-" : "+") + Math.abs(e);
        return k == 1 ? s + exponent : s.charAt(0) + "." + s.substring(1) + exponent;
    }

    /** {@code decodeURIComponent}, which throws on a malformed escape. */
    static String decodeUriComponent(String s) {
        if (s.indexOf('%') < 0) {
            return s;
        }
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c != '%') {
                out.append(c);
                i++;
                continue;
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            while (i < s.length() && s.charAt(i) == '%') {
                if (i + 2 >= s.length()) {
                    throw new IllegalArgumentException("URI malformed");
                }
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) {
                    throw new IllegalArgumentException("URI malformed");
                }
                bytes.write(hi * 16 + lo);
                i += 3;
            }
            try {
                out.append(StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes.toByteArray())));
            } catch (CharacterCodingException error) {
                throw new IllegalArgumentException("URI malformed");
            }
        }
        return out.toString();
    }

    /** {@code JSON.stringify(node, null, 2)} when {@code pretty}, {@code JSON.stringify(node)} otherwise. */
    static String stringify(JsonNode node, boolean pretty) {
        if (node == null) {
            return "undefined";
        }
        StringBuilder out = new StringBuilder();
        write(out, node, pretty ? "" : null);
        return out.toString();
    }

    private static void write(StringBuilder out, JsonNode node, String indent) {
        if (node.isNull()) {
            out.append("null");
        } else if (node.isBoolean()) {
            out.append(node.booleanValue());
        } else if (node.isNumber()) {
            double d = node.doubleValue();
            out.append(Double.isInfinite(d) || Double.isNaN(d) ? "null" : number(d));
        } else if (node.isString()) {
            quote(out, node.stringValue());
        } else if (node.isArray()) {
            if (node.isEmpty()) {
                out.append("[]");
                return;
            }
            String inner = indent == null ? null : indent + "  ";
            out.append('[');
            for (int i = 0; i < node.size(); i++) {
                out.append(i == 0 ? "" : ",");
                if (inner != null) {
                    out.append('\n').append(inner);
                }
                write(out, node.get(i), inner);
            }
            if (inner != null) {
                out.append('\n').append(indent);
            }
            out.append(']');
        } else {
            List<Map.Entry<String, JsonNode>> members = entries(node);
            if (members.isEmpty()) {
                out.append("{}");
                return;
            }
            String inner = indent == null ? null : indent + "  ";
            out.append('{');
            boolean first = true;
            for (Map.Entry<String, JsonNode> e : members) {
                out.append(first ? "" : ",");
                first = false;
                if (inner != null) {
                    out.append('\n').append(inner);
                }
                quote(out, e.getKey());
                out.append(inner != null ? ": " : ":");
                write(out, e.getValue(), inner);
            }
            if (inner != null) {
                out.append('\n').append(indent);
            }
            out.append('}');
        }
    }

    private static void quote(StringBuilder out, String s) {
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    boolean lone = Character.isHighSurrogate(c)
                            ? i + 1 >= s.length() || !Character.isLowSurrogate(s.charAt(i + 1))
                            : Character.isLowSurrogate(c) && (i == 0 || !Character.isHighSurrogate(s.charAt(i - 1)));
                    if (c < 0x20 || lone) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    static ArrayNode array(List<? extends JsonNode> items) {
        ArrayNode out = NODES.arrayNode();
        items.forEach(out::add);
        return out;
    }

    static ArrayNode strings(List<String> items) {
        ArrayNode out = NODES.arrayNode();
        items.forEach(out::add);
        return out;
    }

    /** A copy safe to hand out: containers are deep-copied, values are immutable already. */
    static JsonNode copy(JsonNode node) {
        return node.isContainer() ? node.deepCopy() : node;
    }
}

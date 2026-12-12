package tech.openpredicate.schema;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Seeded random resource schemas and generator options, for the differential corpus. They lean on
 * the inputs where a port goes wrong: odd property names, refs and cycles, allOf, inferred and
 * union types, closed domains, extensions, and option combinations that warn or throw.
 */
final class RandomResources {

    private static final JsonNodeFactory F = JsonNodeFactory.instance;
    private static final String[] NAMES = {
        "id", "name", "status", "tags", "owner", "createdAt", "a.b", "a[0]", "$x", "$$y", "a-b", "a_b", "10", "2",
        "__proto__", "constructor", "naïve", "x y", "\\back", "_lead", "trail_", "Ⅻ", "😀", "z", "Size", "", "*",
    };
    private static final String[] FORMATS = {"date", "date-time", "time", "uuid", "email", "uri", "ipv4", "duration", "regex", "hostname"};
    private static final String[] OPERATORS = {
        "$and", "$or", "$nor", "$not", "$eq", "$ne", "$in", "$nin", "$gt", "$gte", "$lt", "$lte", "$exists", "$isNull",
        "$unknownAs", "$like", "$nlike", "$ilike", "$nilike", "$startsWith", "$endsWith", "$contains", "$regex", "$flags",
        "$between", "$nbetween", "$type", "$some", "$every", "$hasAll", "$size", "$field", "$literal", "$search",
    };
    private static final String[] PROFILES = {"strings", "regex", "ranges", "types", "collections", "refs", "text"};

    private final Random random;

    RandomResources(long seed) {
        this.random = new Random(seed);
    }

    private boolean chance(double p) {
        return random.nextDouble() < p;
    }

    private <T> T pick(T[] values) {
        return values[random.nextInt(values.length)];
    }

    ObjectNode resource() {
        ObjectNode root = F.objectNode();
        if (chance(0.7)) {
            root.put("title", chance(0.9) ? "R" + random.nextInt(1000) : null);
        }
        if (chance(0.5)) {
            root.put("$id", "https://example.com/r" + random.nextInt(1000) + ".json");
        }
        ObjectNode defs = F.objectNode();
        int ndefs = random.nextInt(3);
        for (int i = 0; i < ndefs; i++) {
            defs.set("D" + i, property(2, ndefs));
        }
        if (chance(0.3)) {
            ObjectNode node = defs.putObject("Node");
            node.put("type", "object");
            ObjectNode props = node.putObject("properties");
            props.putObject("label").put("type", "string");
            props.putObject("next").put("$ref", "#/$defs/Node");
            ObjectNode kids = props.putObject("kids");
            kids.put("type", "array");
            kids.putObject("items").put("$ref", "#/$defs/Node");
        }
        if (!defs.isEmpty()) {
            root.set("$defs", defs);
        }
        root.put("type", "object");
        root.set("properties", properties(0, defs.size()));
        root.set("required", required(root.get("properties")));
        if (chance(0.15)) {
            ArrayNode allOf = root.putArray("allOf");
            ObjectNode branch = allOf.addObject();
            branch.set("properties", properties(1, defs.size()));
            branch.set("required", required(branch.get("properties")));
            if (ndefs > 0) {
                allOf.addObject().put("$ref", "#/$defs/D0");
            }
        }
        return root;
    }

    private ObjectNode properties(int depth, int ndefs) {
        ObjectNode props = F.objectNode();
        int n = 1 + random.nextInt(depth == 0 ? 8 : 4);
        for (int i = 0; i < n; i++) {
            props.set(pick(NAMES), property(depth, ndefs));
        }
        return props;
    }

    private ArrayNode required(JsonNode properties) {
        ArrayNode required = F.arrayNode();
        for (String name : properties.propertyNames()) {
            if (chance(0.4)) {
                required.add(name);
            }
        }
        if (chance(0.05)) {
            required.add("missing");
        }
        return required;
    }

    private ObjectNode property(int depth, int ndefs) {
        ObjectNode p = F.objectNode();
        int kind = random.nextInt(depth >= 3 ? 9 : 14);
        switch (kind) {
            case 0 -> {
                p.put("type", "string");
                if (chance(0.5)) {
                    p.put("format", pick(FORMATS));
                }
                if (chance(0.2)) {
                    p.put("pattern", "^[a-z]+$");
                }
                if (chance(0.2)) {
                    p.put("minLength", random.nextInt(3));
                }
            }
            case 1 -> {
                p.put("type", chance(0.5) ? "number" : "integer");
                if (chance(0.5)) {
                    p.put("minimum", chance(0.5) ? random.nextInt(10) : random.nextDouble());
                }
                if (chance(0.3)) {
                    p.put("exclusiveMaximum", 1e21);
                }
                if (chance(0.2)) {
                    p.put("multipleOf", 0.5);
                }
            }
            case 2 -> p.put("type", "boolean");
            case 3 -> {
                ArrayNode values = p.putArray("enum");
                values.add("a").add("b");
                if (chance(0.3)) {
                    values.add(3);
                }
                if (chance(0.3)) {
                    values.addNull();
                }
                if (chance(0.5)) {
                    p.put("type", "string");
                }
            }
            case 4 -> {
                ArrayNode union = p.putArray(chance(0.5) ? "oneOf" : "anyOf");
                union.addObject().put("const", "on").put("description", "On.");
                ObjectNode off = union.addObject().put("const", "off");
                if (chance(0.5)) {
                    off.put("description", "Off.");
                }
                if (chance(0.3)) {
                    union.addObject().put("type", "string");
                }
                if (chance(0.5)) {
                    p.putArray("type").add("string").add("null");
                }
            }
            case 5 -> {
                ArrayNode types = p.putArray("type");
                types.add(pick(new String[] {"string", "number", "integer", "boolean"}));
                types.add(pick(new String[] {"null", "string", "object", "array", "number"}));
                if (chance(0.3)) {
                    p.put("format", pick(FORMATS));
                }
            }
            case 6 -> p.put("const", chance(0.5) ? "fixed" : null);
            case 7 -> p.put("description", "untyped");
            case 8 -> {
                if (ndefs > 0) {
                    p.put("$ref", "#/$defs/D" + random.nextInt(ndefs));
                } else {
                    p.put("$ref", chance(0.5) ? "#" : "#/properties/" + pick(NAMES).replace("~", "~0").replace("/", "~1"));
                }
            }
            case 9, 10 -> {
                p.put("type", chance(0.8) ? "array" : null);
                if (chance(0.2)) {
                    p.putArray("type").add("array").add("null");
                }
                if (chance(0.85)) {
                    p.set("items", chance(0.1) ? F.booleanNode(true) : property(depth + 1, ndefs));
                }
            }
            case 11, 12 -> {
                if (chance(0.85)) {
                    p.put("type", "object");
                }
                if (chance(0.2)) {
                    p.putArray("type").add("object").add("null");
                }
                p.set("properties", properties(depth + 1, ndefs));
                p.set("required", required(p.get("properties")));
            }
            default -> {
                ArrayNode allOf = p.putArray("allOf");
                allOf.add(property(depth + 1, ndefs));
                allOf.add(property(depth + 1, ndefs));
            }
        }
        if (chance(0.3)) {
            p.put("description", "d" + random.nextInt(100));
        }
        if (chance(0.06)) {
            p.put("x-open-predicate", false);
        } else if (chance(0.04)) {
            p.putObject("x-open-predicate").put("queryable", false);
        } else if (chance(0.08)) {
            ArrayNode ops = p.putObject("x-open-predicate").putArray("operators");
            int n = random.nextInt(4);
            for (int i = 0; i < n; i++) {
                ops.add(pick(OPERATORS));
            }
        }
        return p;
    }

    ObjectNode options(JsonNode resource) {
        ObjectNode o = F.objectNode();
        if (chance(0.3)) {
            o.put("id", "https://api.example.com/f" + random.nextInt(100) + ".json");
        }
        if (chance(0.1)) {
            o.put("title", "T");
        }
        if (chance(0.1)) {
            o.put("source", "src.json");
        }
        if (chance(0.5)) {
            ArrayNode profiles = o.putArray("profiles");
            if (!chance(0.03)) {
                profiles.add("core");
            }
            for (String p : PROFILES) {
                if (chance(0.4)) {
                    profiles.add(p);
                }
            }
            if (chance(0.02)) {
                profiles.add("geo");
            }
        }
        if (chance(0.15)) {
            o.set("operators", operators(0.5));
        }
        if (chance(0.25)) {
            o.set("dropOperators", operators(0.15));
        }
        if (chance(0.2)) {
            o.put("shorthand", false);
        }
        if (chance(0.25)) {
            o.put("maxFilterDepth", 1 + random.nextInt(3));
        }
        if (chance(0.3)) {
            o.put("maxDepth", random.nextInt(4));
        }
        if (chance(0.25)) {
            o.put("descriptions", pick(new String[] {"all", "brief", "none", ""}));
        }
        if (chance(0.15)) {
            ArrayNode include = o.putArray("include");
            List<String> names = new ArrayList<>(resource.get("properties").propertyNames());
            names.add("nope");
            names.add("owner.name");
            for (String n : names) {
                if (chance(0.5)) {
                    include.add(n);
                }
            }
        }
        if (chance(0.15)) {
            ArrayNode exclude = o.putArray("exclude");
            exclude.add(pick(NAMES) + (chance(0.5) ? "*" : ""));
            if (chance(0.3)) {
                exclude.add("*." + pick(NAMES));
            }
        }
        if (chance(0.2)) {
            ObjectNode limits = o.putObject("limits");
            for (String k : new String[] {"maxDepth", "maxClauses", "maxSetLength"}) {
                if (chance(0.5)) {
                    limits.put(k, chance(0.95) ? 1 + random.nextInt(50) : 0);
                }
            }
            if (chance(0.03)) {
                limits.put("maxNesting", 3);
            }
        }
        return o;
    }

    private ArrayNode operators(double p) {
        ArrayNode ops = F.arrayNode();
        for (String op : OPERATORS) {
            if (chance(p)) {
                ops.add(op);
            }
        }
        if (chance(0.02)) {
            ops.add("$bogus");
        }
        return ops;
    }
}

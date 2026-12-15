package tech.openpredicate.jpa;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import tech.openpredicate.Condition;
import tech.openpredicate.Pointers;
import tech.openpredicate.Problem;
import tools.jackson.databind.JsonNode;

/**
 * Compiles a filter, once, into a {@link Clause}: every check that depends only on the filter, the
 * binding and the entity's attributes happens here, so that a {@link Problem} comes from
 * {@code compile} rather than from inside a query.
 *
 * <p>A port of open-predicate-python's {@code openpredicate.sql}, PostgreSQL dialect, with typed
 * attributes in place of its typed columns.
 */
final class Compiler {

    static final Map<String, Set<String>> PROFILES = Map.of(
            "core", Set.of("$and", "$or", "$nor", "$not", "$eq", "$ne", "$in", "$nin", "$gt", "$gte", "$lt", "$lte", "$exists",
                    "$isNull", "$unknownAs"),
            "strings", Set.of("$like", "$nlike", "$ilike", "$nilike", "$startsWith", "$endsWith", "$contains"),
            "ranges", Set.of("$between", "$nbetween"),
            "collections", Set.of("$some", "$every", "$hasAll", "$size"),
            "regex", Set.of("$regex", "$flags"),
            "types", Set.of("$type"),
            "refs", Set.of("$field", "$literal"),
            "text", Set.of("$search"));

    /** The logical operators of §4.1, in a filter, in the order §2.1 lists them. */
    private static final List<String> LOGICAL = List.of("$and", "$or", "$nor", "$not");

    /** The operators of a constraint, in the order §2.1 lists them, for {@code acceptedOperators} (§8). */
    private static final List<String> FIELD = List.of("$eq", "$ne", "$in", "$nin", "$gt", "$gte", "$lt", "$lte", "$exists", "$isNull",
            "$not", "$unknownAs", "$like", "$nlike", "$ilike", "$nilike", "$startsWith", "$endsWith", "$contains", "$regex", "$flags",
            "$between", "$nbetween", "$type", "$some", "$every", "$hasAll", "$size", "$search");

    /** Every operator of the language, implemented or not. */
    private static final Set<String> LANGUAGE = new HashSet<>();

    static {
        PROFILES.values().forEach(LANGUAGE::addAll);
    }

    private static final Map<String, String> ORDER = Map.of("$gt", ">", "$gte", ">=", "$lt", "<", "$lte", "<=");

    private final JpaBinding<?> binding;
    private final Set<String> operators = new HashSet<>();
    private final Set<String> profiles;
    private final String prefix;
    private int aliases;

    Compiler(JpaBinding<?> binding, Options options) {
        this.binding = binding;
        this.profiles = options.profiles();
        this.prefix = options.pointerPrefix();
        for (String profile : profiles) {
            operators.addAll(PROFILES.get(profile));
        }
    }

    Clause compile(JsonNode filter) {
        return filter(filter, List.of(), null);
    }

    /**
     * A value a constraint applies to, and the path from the record to it. {@code itself} unless
     * it is an element of the array at that path, or its length, which hold no member of it and
     * so are not what the binding declines operators on.
     */
    private record Acc(Object value, List<Object> segments, boolean itself) {
        Acc(Object value, List<Object> segments) {
            this(value, segments, true);
        }
    }

    /** The length of a document array, for {@code $size}: a number that cannot be absent. */
    private record Length(Sql expr) {}

    /**
     * Inside a quantifier (§5.9): paths resolve against an element, and exposing the array exposes
     * them (§3.5). {@code outer} is the array's path from the record, which is how the binding
     * names a member that is excluded or listed.
     */
    private record Scope(List<Object> outer, Doc doc, Typed.Plural plural) {}

    private String at(List<Object> path) {
        return Pointers.of(prefix, path);
    }

    /** {@code op}, written in a filter if {@code acc} is null, otherwise in a constraint on {@code acc}. */
    private void offered(String op, List<Object> path, Acc acc) {
        if (!LANGUAGE.contains(op)) {
            throw new Problem(Condition.MALFORMED_QUERY, op + " is not an OpenPredicate operator.", at(path));
        }
        if (!operators.contains(op)) {
            throw new Problem(Condition.UNSUPPORTED_OPERATOR, op + " is not offered here. This endpoint offers "
                    + String.join(", ", profiles) + ".", at(path), Map.of("acceptedOperators", accepted(acc, Set.of())));
        }
    }

    /**
     * What the binding declines on the path (§2.1): {@code $exists} on a column whose NULL could be
     * absent or null (§4.2), and what would compare a member it keeps private (§3.5).
     */
    private void declined(Acc acc, String op, List<Object> path) {
        if (!acc.itself() || !binding.declined(acc.segments()).contains(op)) {
            return;
        }
        String why = op.equals("$exists")
                ? "its column stores an absent member and a null one alike, as NULL (§4.2)"
                : "it holds a member this endpoint keeps private, which " + op + " would compare (§3.5)";
        throw new Problem(Condition.UNSUPPORTED_OPERATOR, op + " is not available on this field: " + why + ".", at(path),
                Map.of("acceptedOperators", accepted(acc, Set.of())));
    }

    /**
     * The operators accepted where a clause was written (§8): the logical operators offered, in a
     * filter, or those offered on the path, less what the binding declines there and {@code also}.
     */
    private List<String> accepted(Acc acc, Set<String> also) {
        Set<String> declined = acc == null || !acc.itself() ? Set.of() : binding.declined(acc.segments());
        List<String> out = new ArrayList<>();
        for (String op : acc == null ? LOGICAL : FIELD) {
            if (operators.contains(op) && !declined.contains(op) && !also.contains(op)) {
                out.add(op);
            }
        }
        return out;
    }

    // -- filters ----------------------------------------------------------------------------------

    /** A filter over the record, or, with {@code scope}, over one element of an array (§5.9). */
    private Clause filter(JsonNode node, List<Object> path, Scope scope) {
        if (!node.isObject()) {
            throw new Problem(Condition.MALFORMED_QUERY, "A filter is a JSON object.", at(path));
        }
        List<Clause> parts = new ArrayList<>();
        for (Map.Entry<String, JsonNode> entry : node.properties()) {
            String key = entry.getKey();
            JsonNode member = entry.getValue();
            List<Object> here = Paths.append(path, key);
            if (key.equals("$and") || key.equals("$or") || key.equals("$nor")) {
                offered(key, here, null);
                if (!member.isArray()) {
                    throw new Problem(Condition.MALFORMED_QUERY, key + " takes an array of filters.", at(here));
                }
                List<Clause> inner = new ArrayList<>();
                for (int n = 0; n < member.size(); n++) {
                    inner.add(filter(member.get(n), Paths.append(here, n), scope));
                }
                if (inner.isEmpty()) {
                    parts.add(key.equals("$or") ? Clause.FALSE : Clause.TRUE);
                } else if (key.equals("$and")) {
                    parts.add(Clause.and(inner));
                } else if (key.equals("$or")) {
                    parts.add(Clause.or(inner));
                } else {
                    parts.add(Clause.not(Clause.or(inner)));
                }
            } else if (key.equals("$not")) {
                offered(key, here, null);
                parts.add(Clause.not(filter(member, here, scope)));
            } else if (key.startsWith("$") && !key.startsWith("$$")) {
                throw new Problem(Condition.MALFORMED_QUERY, key + " is not a logical operator.", at(here));
            } else {
                parts.add(constraint(accessor(key, here, scope), member, here, scope));
            }
        }
        return parts.isEmpty() ? Clause.TRUE : Clause.and(parts);
    }

    private Acc accessor(String key, List<Object> path, Scope scope) {
        List<Object> segments;
        try {
            segments = Paths.parse(key);
        } catch (IllegalArgumentException malformed) {
            throw new Problem(Condition.MALFORMED_QUERY, malformed.getMessage() + ".", at(path));
        }
        List<Object> outer = scope == null ? List.of() : scope.outer();
        List<Object> full = Paths.concat(outer, segments);
        if (scope == null ? !binding.allows(full) : !binding.allowsMember(outer, segments)) {
            throw new Problem(Condition.UNKNOWN_FIELD, "\"" + key + "\" is not a queryable path.", at(path),
                    Map.of("queryableFields", queryableAt(outer)));
        }
        if (scope != null && scope.doc() != null) {
            Doc element = scope.doc().at(segments); // §3.4: paths resolve against the element
            return new Acc(element, element.segments);
        }
        if (scope != null) {
            return new Acc(typedElement(scope, full, key, path), full);
        }
        JpaBinding.Location location = binding.locate(full);
        if (location instanceof JpaBinding.Attribute attribute) {
            try {
                return new Acc(Typed.resolve(binding.managed, null, attribute.segments(), key, binding.absence(full)), full);
            } catch (Typed.Unresolved unresolved) {
                throw new Problem(Condition.UNKNOWN_FIELD, "\"" + key + "\" is not a queryable path: " + unresolved.getMessage() + ".",
                        at(path), Map.of("queryableFields", List.copyOf(new TreeSet<>(binding.fields()))));
            }
        }
        if (location instanceof JpaBinding.Document) {
            Doc value = Doc.root().at(segments);
            return new Acc(value, value.segments);
        }
        throw new Problem(Condition.UNKNOWN_FIELD, "\"" + key + "\" is not stored anywhere this endpoint can read.", at(path));
    }

    /**
     * The paths exposed where an unknown one was written (§8): the allowlist, or, inside a
     * quantifier, the members of that array's elements as they are written there (§3.5): those
     * the entity model says a typed collection's elements hold, and those listed under the array.
     * In a document, only the listed ones are known.
     */
    private List<String> queryableAt(List<Object> outer) {
        if (outer.isEmpty()) {
            return List.copyOf(new TreeSet<>(binding.fields()));
        }
        String prefix = Paths.keyForm(outer) + ".";
        TreeSet<String> members = new TreeSet<>(binding.members(outer));
        for (String field : binding.fields()) {
            if (field.startsWith(prefix) && !field.equals(prefix + "*")) {
                members.add(field.substring(prefix.length()));
            }
        }
        return List.copyOf(members);
    }

    /** A path inside a quantifier over a typed collection, resolved against its element. */
    private Typed.Value typedElement(Scope scope, List<Object> full, String key, List<Object> path) {
        Typed.Plural plural = scope.plural();
        JpaBinding.Location collection = binding.locate(scope.outer());
        JpaBinding.Location location = binding.locate(full);
        if (collection instanceof JpaBinding.Attribute c && location instanceof JpaBinding.Attribute a
                && a.segments().size() >= c.segments().size() && a.segments().subList(0, c.segments().size()).equals(c.segments())) {
            List<Object> relative = a.segments().subList(c.segments().size(), a.segments().size());
            Model.Element element = plural.attr().element();
            try {
                Typed.Value value = Typed.resolve(element.managed(), element.basic(), relative, key, binding.absence(full));
                if (value instanceof Typed.Nothing) {
                    // A key into a scalar, or an index into an object: a member no element can hold (§3.5).
                    throw new Problem(Condition.UNKNOWN_FIELD, "\"" + key + "\" is not a member an element of " + plural.what() + " can hold.",
                            at(path), Map.of("queryableFields", queryableAt(scope.outer())));
                }
                return value;
            } catch (Typed.Unresolved unresolved) {
                throw new Problem(Condition.UNKNOWN_FIELD, "\"" + key + "\" is not a queryable path: " + unresolved.getMessage() + ".",
                        at(path), Map.of("queryableFields", queryableAt(scope.outer())));
            }
        }
        throw new Problem(Condition.UNKNOWN_FIELD, "\"" + key + "\" is not stored in an element of " + plural.what() + ".", at(path));
    }

    // -- constraints ------------------------------------------------------------------------------

    private Clause constraint(Acc acc, JsonNode node, List<Object> path, Scope scope) {
        if (!node.isObject()) {
            declined(acc, "$eq", path); // §4.7: the shorthand is $eq
            return eq(acc, node, path); // §5.1: a bare scalar is $eq
        }
        List<Clause> parts = new ArrayList<>();
        for (Map.Entry<String, JsonNode> entry : node.properties()) {
            String op = entry.getKey();
            List<Object> here = Paths.append(path, op);
            offered(op, here, acc);
            declined(acc, op, here);
            if (!op.equals("$unknownAs")) {
                parts.add(operator(acc, op, entry.getValue(), here, scope));
            }
        }
        Clause clause = parts.isEmpty() ? Clause.TRUE : Clause.and(parts);
        if (node.has("$unknownAs")) {
            // §4.6: resolves this constraint object's UNKNOWN, after any $not in it.
            clause = Clause.unknownAs(clause, node.get("$unknownAs").asBoolean());
        }
        return clause;
    }

    private Clause operator(Acc acc, String op, JsonNode operand, List<Object> path, Scope scope) {
        Object v = acc.value();
        switch (op) {
            case "$eq":
                return eq(acc, operand, path);
            case "$ne":
                return Clause.not(eq(acc, operand, path));
            case "$in":
            case "$nin": {
                List<Clause> members = new ArrayList<>();
                for (int n = 0; n < operand.size(); n++) {
                    members.add(eq(acc, operand.get(n), Paths.append(path, n)));
                }
                Clause any = members.isEmpty() ? Clause.FALSE : Clause.or(members);
                return op.equals("$in") ? any : Clause.not(any);
            }
            case "$gt":
            case "$gte":
            case "$lt":
            case "$lte":
                return order(acc, op, operand, path);
            case "$exists": {
                // §4.2: total, never UNKNOWN.
                boolean exists = operand.asBoolean();
                if (v instanceof Typed.Nothing) {
                    return exists ? Clause.FALSE : Clause.TRUE;
                }
                if (v instanceof Doc doc && doc.canBeAbsent) {
                    return Clause.of(exists ? Sql.of("(NOT ", doc.missing(), ")") : doc.missing());
                }
                Typed.Presence present = v instanceof Typed.Value value ? value.present() : null;
                if (present == null) {
                    // An element of an array, an array's length, a collection: always there. A typed
                    // member whose NULL could be either state was declined before it got here.
                    return exists ? Clause.TRUE : Clause.FALSE;
                }
                return Typed.exists(present, exists);
            }
            case "$isNull":
                return isNull(v, operand.asBoolean(), path);
            case "$not":
                return Clause.not(constraint(acc, operand, path, scope)); // §5.13
            case "$like":
            case "$nlike":
            case "$ilike":
            case "$nilike": {
                Clause matched = like(acc, op, operand.asString(), op.equals("$ilike") || op.equals("$nilike"), path);
                return op.equals("$like") || op.equals("$ilike") ? matched : Clause.not(matched);
            }
            case "$startsWith":
            case "$endsWith":
            case "$contains":
                return substring(acc, op, operand.asString(), path);
            case "$between":
            case "$nbetween": {
                JsonNode lo = operand.get(0);
                JsonNode hi = operand.get(1);
                refs(acc, lo, Paths.append(path, 0));
                refs(acc, hi, Paths.append(path, 1));
                if (!classOf(lo).equals(classOf(hi))) {
                    return Clause.UNKNOWN; // §5.3: bounds of different types are UNKNOWN
                }
                Clause inside = Clause.and(List.of(order(acc, "$gte", lo, Paths.append(path, 0)), order(acc, "$lte", hi, Paths.append(path, 1))));
                if (emptyRange(lo, hi)) {
                    // §5.3: an empty range is FALSE for every value, absent, null and mistyped
                    // included. Building `inside` above still checked the bounds against the field.
                    return op.equals("$between") ? Clause.FALSE : Clause.TRUE;
                }
                return op.equals("$between") ? inside : Clause.not(inside);
            }
            case "$some":
            case "$every":
            case "$hasAll":
            case "$size":
                return collection(acc, op, operand, path, scope);
            default:
                throw new Problem(Condition.UNSUPPORTED_OPERATOR, op + " is not implemented here.", at(path));
        }
    }

    // -- core -------------------------------------------------------------------------------------

    /** {@code lo > hi} for two bounds of the same class: numbers by value, strings by code point (§5.2). */
    static boolean emptyRange(JsonNode lo, JsonNode hi) {
        if (lo.isNumber() && hi.isNumber()) {
            return lo.decimalValue().compareTo(hi.decimalValue()) > 0;
        }
        if (lo.isTextual() && hi.isTextual()) {
            int[] a = lo.asText().codePoints().toArray();
            int[] b = hi.asText().codePoints().toArray();
            return Arrays.compare(a, b) > 0;
        }
        return false;
    }

    static String classOf(JsonNode value) {
        if (value.isNull()) {
            return "null";
        }
        if (value.isBoolean()) {
            return "boolean";
        }
        if (value.isNumber()) {
            return "number";
        }
        if (value.isString()) {
            return "string";
        }
        return value.isArray() ? "array" : "object";
    }

    /** §5.11 is not implemented: an operand that is a reference is refused, not compared as data. */
    private void refs(Acc acc, JsonNode operand, List<Object> path) {
        if (operand.isObject()) {
            for (String member : List.of("$field", "$literal")) {
                if (operand.has(member)) {
                    offered(member, Paths.append(path, member), acc);
                }
            }
        }
    }

    private static String typedClass(Object v) {
        if (v instanceof Typed.Basic basic) {
            return basic.type().klass();
        }
        if (v instanceof Length) {
            return "number";
        }
        return v instanceof Typed.Plural ? "array" : "object";
    }

    private static boolean typed(Object v) {
        return v instanceof Typed.Value || v instanceof Length;
    }

    /** §4.3: an operand a typed attribute could never hold is rejected at the boundary. */
    private void checkClass(Object v, String klass, List<Object> path) {
        String holds = typedClass(v);
        if (!klass.equals(holds)) {
            throw new Problem(Condition.INVALID_OPERAND, "This field holds " + article(holds) + "; got " + article(klass) + ".", at(path),
                    Map.of("accepted", Map.of("type", holds)));
        }
    }

    private static String article(String klass) {
        return (klass.equals("array") || klass.equals("object") ? "an " : "a ") + klass;
    }

    /** §5.1, §4.2, §4.3: absent is UNKNOWN; null is UNKNOWN unless the operand is null; a different type is FALSE. */
    private Clause eq(Acc acc, JsonNode operand, List<Object> path) {
        refs(acc, operand, path);
        Object v = acc.value();
        String klass = classOf(operand);
        if (v instanceof Typed.Nothing) {
            return Clause.UNKNOWN;
        }
        if (typed(v)) {
            if (klass.equals("null")) {
                return isNull(v, true, path);
            }
            checkClass(v, klass, path);
            if (v instanceof Typed.Basic basic) {
                return Typed.equal(basic, operand, at(path));
            }
            if (v instanceof Length length) {
                return Clause.of(Sql.of("(", length.expr(), " = cast(", Sql.param(operand.decimalValue()), " as numeric))"));
            }
            throw new Problem(Condition.UNSUPPORTED_OPERATOR, "Comparing a typed " + typedClass(v)
                    + " with " + article(klass) + " is not implemented here.", at(path));
        }
        Doc doc = (Doc) v;
        if (klass.equals("null")) {
            return Clause.of(doc.canBeAbsent ? Sql.of("(CASE WHEN ", doc.missing(), " THEN NULL ELSE ", doc.isNull(), " END)") : doc.isNull());
        }
        Sql compared;
        if (klass.equals("array") || klass.equals("object")) {
            compared = Sql.of("coalesce(", doc.equals(operand), ", false)");
        } else if (klass.equals("boolean")) {
            compared = doc.equals(operand);
        } else {
            compared = Sql.of("(CASE WHEN ", doc.isClass(klass), " THEN ", doc.equals(operand), " ELSE false END)");
        }
        return Clause.of(Sql.of("(CASE WHEN ", doc.unknown(), " THEN NULL ELSE ", compared, " END)"));
    }

    private Clause isNull(Object v, boolean isNull, List<Object> path) {
        if (v instanceof Typed.Nothing) {
            return Clause.UNKNOWN;
        }
        if (v instanceof Typed.Basic basic) {
            return Typed.isNull(basic, isNull);
        }
        if (v instanceof Length length) {
            return Clause.of(Sql.of("(", length.expr(), isNull ? " IS NULL)" : " IS NOT NULL)"));
        }
        if (v instanceof Typed.Plural plural) {
            return Typed.unlessAbsent(plural.present(), isNull ? Clause.FALSE : Clause.TRUE); // a collection is never null
        }
        if (v instanceof Typed.Composite composite) {
            if (composite.element()) {
                return Typed.unlessAbsent(composite.present(), isNull ? Clause.FALSE : Clause.TRUE); // an element is never null
            }
            if (composite.ref() == null) {
                throw new Problem(Condition.UNSUPPORTED_OPERATOR,
                        "Whether an embeddable or an association inside an element at a position is null is not implemented here.", at(path));
            }
            return Typed.isNull(composite, isNull);
        }
        Doc doc = (Doc) v;
        // jsonb_typeof of a missing member is NULL already; the CASE says so rather than relying on it.
        Sql test = isNull ? doc.isNull() : Sql.of("(NOT ", doc.isNull(), ")");
        return Clause.of(doc.canBeAbsent ? Sql.of("(CASE WHEN ", doc.missing(), " THEN NULL ELSE ", test, " END)") : test);
    }

    /** §5.2: two numbers or two strings, otherwise UNKNOWN. Strings by code point. */
    private Clause order(Acc acc, String op, JsonNode operand, List<Object> path) {
        refs(acc, operand, path);
        Object v = acc.value();
        String klass = classOf(operand);
        if (!klass.equals("number") && !klass.equals("string")) {
            return Clause.UNKNOWN;
        }
        if (v instanceof Typed.Nothing) {
            return Clause.UNKNOWN;
        }
        if (typed(v)) {
            checkClass(v, klass, path);
            if (v instanceof Length length) {
                return Clause.of(Sql.of("(", length.expr(), " " + ORDER.get(op) + " cast(", Sql.param(operand.decimalValue()), " as numeric))"));
            }
            return Typed.order((Typed.Basic) v, op, operand, at(path));
        }
        Doc doc = (Doc) v;
        return Clause.of(Sql.of("(CASE WHEN ", doc.isClass(klass), " THEN ", doc.ordered(ORDER.get(op), operand), " END)"));
    }

    // -- strings (§5.5, §5.6) ---------------------------------------------------------------------

    /** A string operator on a typed value: UNKNOWN for any other type, null and absent included (§4.3). */
    private boolean typedString(Acc acc, String op, List<Object> path) {
        if (acc.value() instanceof Typed.Basic basic && basic.type().klass().equals("string")) {
            if (basic.type().temporal()) {
                throw new Problem(Condition.UNSUPPORTED_OPERATOR, op + " is not available on " + basic.what()
                        + ", which is stored as a date, not as text.", at(path),
                        Map.of("acceptedOperators", accepted(acc, PROFILES.get("strings"))));
            }
            return true;
        }
        return false;
    }

    private Clause like(Acc acc, String op, String pattern, boolean fold, List<Object> path) {
        Object v = acc.value();
        if (typed(v) || v instanceof Typed.Nothing) {
            return typedString(acc, op, path) ? Typed.like((Typed.Basic) v, pattern, fold, at(path)) : Clause.UNKNOWN;
        }
        // PostgreSQL's LIKE is case-sensitive, and its escape character is §5.5's \. ILIKE folds
        // case as the database's LC_CTYPE does.
        Doc doc = (Doc) v;
        Sql test = Sql.of("(", doc.text(), fold ? " ILIKE " : " LIKE ", "cast(", Sql.param(pattern), " as text) ESCAPE '\\')");
        return onString(doc, test);
    }

    /** Literal and case-sensitive; {@code %} and {@code _} mean nothing here. An empty operand is TRUE for any string. */
    private Clause substring(Acc acc, String op, String text, List<Object> path) {
        Object v = acc.value();
        if (typed(v) || v instanceof Typed.Nothing) {
            return typedString(acc, op, path) ? Typed.substring((Typed.Basic) v, op, text, at(path)) : Clause.UNKNOWN;
        }
        Doc doc = (Doc) v;
        if (text.isEmpty()) {
            return onString(doc, Sql.text("true"));
        }
        Sql t = doc.text();
        Sql p = Sql.of("cast(", Sql.param(text), " as text)");
        Sql test = switch (op) {
            case "$startsWith" -> Sql.of("(strpos(", t, ", ", p, ") = 1)");
            case "$endsWith" -> Sql.of("(right(", t, ", cast(", Sql.param(text.codePointCount(0, text.length())), " as integer)) = ", p, ")");
            default -> Sql.of("(strpos(", t, ", ", p, ") > 0)");
        };
        return onString(doc, test);
    }

    private static Clause onString(Doc doc, Sql test) {
        return Clause.of(Sql.of("(CASE WHEN ", doc.isClass("string"), " THEN ", test, " END)"));
    }

    // -- collections (§5.8, §5.9) -----------------------------------------------------------------

    private Clause collection(Acc acc, String op, JsonNode operand, List<Object> path, Scope scope) {
        Object v = acc.value();
        if (v instanceof Typed.Plural plural) {
            return typedCollection(acc, plural, op, operand, path);
        }
        if (typed(v) || v instanceof Typed.Nothing) {
            return Clause.UNKNOWN; // not an array
        }
        Doc doc = (Doc) v;
        Sql body;
        if (op.equals("$size")) {
            body = sql(constraint(new Acc(new Length(doc.length()), acc.segments(), false), operand, path, scope), path);
        } else if (op.equals("$hasAll")) {
            // Every member of the operand equals some element: set semantics, two-valued.
            List<Sql> members = new ArrayList<>();
            for (int n = 0; n < operand.size(); n++) {
                String alias = alias();
                Clause equal = eq(new Acc(doc.element(alias), acc.segments(), false), operand.get(n), Paths.append(path, n));
                members.add(Sql.of("EXISTS (SELECT 1 FROM ", doc.each(alias), " WHERE coalesce(", sql(equal, path), ", false))"));
            }
            body = members.isEmpty() ? Sql.text("true") : Sql.join(" AND ", members);
        } else {
            String alias = alias();
            Doc element = doc.element(alias);
            Scope inner = new Scope(acc.segments(), element, null);
            Clause condition = operand.isObject() && isFilter(operand)
                    ? filter(operand, path, inner)
                    : constraint(new Acc(element, acc.segments(), false), operand, path, inner);
            // Two-valued over elements: only TRUE satisfies, so UNKNOWN never makes the quantifier UNKNOWN.
            Sql satisfied = Sql.of("coalesce(", sql(condition, path), ", false)");
            body = op.equals("$some")
                    ? Sql.of("EXISTS (SELECT 1 FROM ", doc.each(alias), " WHERE ", satisfied, ")")
                    : Sql.of("(NOT EXISTS (SELECT 1 FROM ", doc.each(alias), " WHERE NOT ", satisfied, "))");
        }
        return Clause.of(Sql.of("(CASE WHEN ", doc.isClass("array"), " THEN ", body, " END)"));
    }

    private Clause typedCollection(Acc acc, Typed.Plural plural, String op, JsonNode operand, List<Object> path) {
        if (!plural.direct()) {
            throw new Problem(Condition.UNSUPPORTED_OPERATOR, op + " is not available on a collection reached through a position in another.",
                    at(path), Map.of("acceptedOperators", accepted(acc, PROFILES.get("collections"))));
        }
        if (op.equals("$size")) {
            return constraint(new Acc(Typed.size(plural), acc.segments(), false), operand, path, null);
        }
        Object element = plural.attr().element().basic() != null
                ? Typed.element(plural)
                : new Typed.Composite("an element of " + plural.what());
        Scope inner = new Scope(acc.segments(), null, plural);
        if (op.equals("$hasAll")) {
            List<Clause> members = new ArrayList<>();
            for (int n = 0; n < operand.size(); n++) {
                members.add(Typed.quantifier(plural, true, eq(new Acc(element, acc.segments(), false), operand.get(n), Paths.append(path, n))));
            }
            return members.isEmpty() ? Clause.TRUE : Clause.and(members);
        }
        Clause condition = operand.isObject() && isFilter(operand)
                ? filter(operand, path, inner)
                : constraint(new Acc(element, acc.segments(), false), operand, path, inner);
        return Typed.quantifier(plural, op.equals("$some"), condition);
    }

    private String alias() {
        return "op_e" + (++aliases);
    }

    private static Sql sql(Clause clause, List<Object> path) {
        Sql sql = clause.sql();
        if (sql == null) {
            throw new IllegalStateException("a typed clause inside a document quantifier at " + path);
        }
        return sql;
    }

    /**
     * §5.8: a quantifier's operand is a Filter if the first member that can only belong to one is
     * a field path, {@code $and}, {@code $or} or {@code $nor}, looking through {@code $not};
     * otherwise a constraint.
     */
    static boolean isFilter(JsonNode node) {
        Boolean classified = classify(node);
        return classified != null && classified;
    }

    private static Boolean classify(JsonNode node) {
        for (Map.Entry<String, JsonNode> entry : node.properties()) {
            String key = entry.getKey();
            if (!key.startsWith("$") || key.startsWith("$$") || key.equals("$and") || key.equals("$or") || key.equals("$nor")) {
                return true;
            }
            if (key.equals("$not") && entry.getValue().isObject()) {
                Boolean inner = classify(entry.getValue());
                if (inner != null) {
                    return inner;
                }
                continue;
            }
            return false;
        }
        return null;
    }
}

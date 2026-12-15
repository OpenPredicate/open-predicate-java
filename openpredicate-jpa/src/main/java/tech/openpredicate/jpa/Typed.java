package tech.openpredicate.jpa;

import jakarta.persistence.Entity;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.ListJoin;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tech.openpredicate.Condition;
import tech.openpredicate.Problem;
import tools.jackson.databind.JsonNode;

/**
 * Typed entity attributes: resolving a path through the entity model, and the criteria a typed
 * value is compared with.
 *
 * <p>A typed attribute stores an absent value and a null one in one NULL, and the binding says
 * which one it is (§4.2, {@link JpaBinding.Absence}): null by default, where the compiler declines
 * {@code $exists}; absent with {@code absentWhenNull}; and either with a presence flag. A member is there when every embeddable and
 * association on its path is, and every position (§3.4), and its own attribute says so; that is
 * what {@code $exists} tests, and {@code $isNull} is UNKNOWN where it fails. A collection
 * attribute is never null: a record without one has an empty array. An operand of a class the
 * attribute can never hold is rejected at the boundary as {@code invalid-operand} (§4.3), as is a
 * date that is not one.
 */
final class Typed {

    private Typed() {}

    /** One step from a typed base: an attribute, or an index into the ordered collection before it. */
    record Step(Model.Attr attr, int index) {
        static Step of(Model.Attr attr) {
            return new Step(attr, -1);
        }
    }

    /** How a typed value is reached at render time, from {@link Render#base}. */
    interface Ref {
        Expression<?> expression(Render r);
    }

    /** Whether the member a path names is there (§4.2): a two-valued predicate, from {@link Render#base}. */
    interface Presence {
        Predicate test(Render r);
    }

    /** What a typed path resolves to. {@code present} is null where the member is always there. */
    sealed interface Value permits Basic, Composite, Plural, Nothing {
        default Presence present() {
            return null;
        }
    }

    /** A value of a basic type: an attribute, an element, an array's size. */
    record Basic(Ref ref, BasicType type, String what, Presence present) implements Value {
        Basic(Ref ref, BasicType type, String what) {
            this(ref, type, what, null);
        }
    }

    /**
     * An embeddable or an associated entity: an object (§4.3). {@code element} for an element of
     * a collection, which is never null; {@code ref} is null for one, and for an object reached
     * through a position, whose nullness is not read here.
     */
    record Composite(Ref ref, String what, Presence present, boolean element) implements Value {
        Composite(String what) {
            this(null, what, null, true);
        }
    }

    /** A collection attribute: an array (§4.3). {@code steps} ends with the collection itself. */
    record Plural(List<Step> steps, Model.Attr attr, String what, Presence present) implements Value {
        /** Whether it can be reached without passing through a position in another collection. */
        boolean direct() {
            return steps.stream().allMatch(s -> s.attr() != null && (s.attr() == attr || s.attr().kind() != Model.Kind.COLLECTION));
        }
    }

    /** A path that resolves to nothing whatever the record holds: a key into a scalar or an array, an index into an object. */
    record Nothing() implements Value {}

    /** A path whose head is typed but which names no persistent attribute. */
    static final class Unresolved extends Exception {
        Unresolved(String message) {
            super(message, null, false, false);
        }
    }

    /**
     * {@code segments}, attribute names and indexes, resolved from {@code managed} (an entity or
     * embeddable) or, when that is null, from a basic element of type {@code basic}.
     */
    static Value resolve(Model.Managed managed, BasicType basic, List<Object> segments, String what, JpaBinding.Absence absence)
            throws Unresolved {
        return resolve(managed, basic, segments, what, false, absence);
    }

    /**
     * With {@code elements}, a key after a collection names a member of its elements, as a path
     * inside a quantifier does (§3.5): for checking a binding's fields.
     */
    static Value resolve(Model.Managed managed, BasicType basic, List<Object> segments, String what, boolean elements) throws Unresolved {
        return resolve(managed, basic, segments, what, elements, null);
    }

    private static Value resolve(Model.Managed managed, BasicType basic, List<Object> segments, String what, boolean elements,
            JpaBinding.Absence absence) throws Unresolved {
        List<Step> steps = new ArrayList<>();
        Object state = managed != null ? managed : basic;
        for (Object segment : segments) {
            if (state instanceof Model.Managed m) {
                if (segment instanceof Integer) {
                    return new Nothing();
                }
                Model.Attr attr = m.attribute((String) segment);
                if (attr == null) {
                    throw new Unresolved("\"" + segment + "\" is not a persistent attribute of " + m);
                }
                switch (attr.kind()) {
                    case BASIC -> state = attr.basic();
                    case EMBEDDED, TO_ONE -> state = attr.target();
                    case COLLECTION -> state = attr;
                    default -> throw new Unresolved(m + "." + segment + " is of a type this compiler does not read ("
                            + attr.type().getName() + ")");
                }
                steps.add(Step.of(attr));
            } else if (state instanceof Model.Attr collection) {
                if (!(segment instanceof Integer index)) {
                    if (!elements || collection.element().managed() == null) {
                        return new Nothing();
                    }
                    Model.Attr attr = collection.element().managed().attribute((String) segment);
                    if (attr == null) {
                        throw new Unresolved("\"" + segment + "\" is not a persistent attribute of " + collection.element().managed());
                    }
                    state = switch (attr.kind()) {
                        case BASIC -> attr.basic();
                        case EMBEDDED, TO_ONE -> attr.target();
                        case COLLECTION -> attr;
                        default -> throw new Unresolved(segment + " is of a type this compiler does not read");
                    };
                    continue;
                }
                if (!collection.ordered()) {
                    throw new Unresolved("positions in " + collection.name() + " are not stored: index it with @OrderColumn");
                }
                steps.add(new Step(null, index));
                state = collection.element().managed() != null ? collection.element().managed() : collection.element().basic();
            } else {
                return new Nothing();
            }
        }
        List<Step> path = List.copyOf(steps);
        String flag = absence == null ? null : absence.flag();
        if (state instanceof BasicType type) {
            JpaBinding.Absence leaf = path.isEmpty() || path.get(path.size() - 1).attr() == null ? null : absence;
            return new Basic(r -> walk(r, r.base, path, 0, type.javaType, flag), type, what, presence(path, leaf));
        }
        if (state instanceof Model.Attr collection) {
            return new Plural(path, collection, what, presence(path, null));
        }
        boolean element = !path.isEmpty() && path.get(path.size() - 1).attr() == null;
        boolean positioned = path.stream().anyMatch(step -> step.attr() == null);
        JpaBinding.Absence leaf = element || positioned ? null : absence;
        return new Composite(positioned ? null : r -> walk(r, r.base, path, 0, Object.class, null), what, presence(path, leaf), element);
    }

    // -- presence (§3.4, §4.2) ----------------------------------------------------------------------

    /** Whether the member at {@code steps} is there, or null if it always is. */
    private static Presence presence(List<Step> steps, JpaBinding.Absence absence) {
        boolean always = absence == null;
        for (int i = 0; i < steps.size() - 1 && always; i++) {
            Model.Attr attr = steps.get(i).attr();
            always = attr != null && attr.kind() != Model.Kind.COLLECTION && attr.kind() != Model.Kind.EMBEDDED
                    && attr.kind() != Model.Kind.TO_ONE;
        }
        return always ? null : r -> present(r, r.base, steps, 0, absence);
    }

    /**
     * Every embeddable and association before the last step is there, every position is, and the
     * last step's own rule holds. An embeddable is there when one of its columns is not NULL,
     * which is when Hibernate reads one; an association, when its row is joined.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Predicate present(Render r, From<?, ?> from, List<Step> steps, int i, JpaBinding.Absence absence) {
        List<Predicate> all = new ArrayList<>();
        for (; i < steps.size(); i++) {
            Model.Attr attr = steps.get(i).attr();
            boolean last = i == steps.size() - 1;
            switch (attr.kind()) {
                case BASIC -> {
                    if (absence != null && absence.flag() == null) {
                        all.add(r.cb.isNotNull(from.get(attr.name())));
                    } else if (absence != null) {
                        Expression<Boolean> flag = from.get(absence.flag());
                        all.add(r.cb.and(r.cb.isNotNull(flag), r.cb.isTrue(flag)));
                    }
                }
                case EMBEDDED -> {
                    if (!last) {
                        all.add(r.cb.isNotNull(from.get(attr.name())));
                        from = r.join(from, attr.name());
                    } else if (absence != null) {
                        all.add(r.cb.isNotNull(from.get(attr.name()))); // absentWhenNull: a NULL embeddable is absent
                    }
                }
                case TO_ONE -> {
                    if (!last || absence != null) {
                        from = r.join(from, attr.name());
                        all.add(r.cb.isNotNull(from));
                    }
                }
                case COLLECTION -> {
                    if (!last) {
                        int index = steps.get(i + 1).index();
                        Subquery<Integer> sub = r.query.subquery(Integer.class);
                        ListJoin<?, ?> element = correlate(sub, from).joinList(attr.name());
                        Render inner = r.element(sub, element);
                        Predicate at = r.cb.equal(element.index(), r.bind(index));
                        Predicate rest = present(inner, element, steps, i + 2, absence);
                        sub.select(r.cb.literal(1));
                        sub.where(rest == null ? at : r.cb.and(at, rest));
                        all.add(r.cb.exists(sub));
                        return r.cb.and(all.toArray(Predicate[]::new));
                    }
                }
                default -> throw new IllegalStateException(attr.toString());
            }
        }
        return all.isEmpty() ? null : r.cb.and(all.toArray(Predicate[]::new));
    }

    /**
     * Whether {@code member}, a path inside a quantifier over {@code collection}, stays among the
     * members its elements hold (§3.5): basic attributes, embeddables, and collections of those.
     * An association leads out of the element to another entity, and is not one of its members.
     * A path that names no attribute is left to resolving it, which says so.
     */
    static boolean withinElement(Model.Attr collection, List<Object> member) {
        Object state = collection;
        for (Object segment : member) {
            if (state instanceof Model.Attr c) {
                Model.Element element = c.element();
                if (segment instanceof Integer) {
                    state = element.managed() != null ? element.managed() : element.basic();
                    continue;
                }
                state = element.managed(); // a key after a collection names a member of its elements
            }
            if (!(state instanceof Model.Managed m) || segment instanceof Integer) {
                return true; // into a scalar, or an index into an object: nothing
            }
            Model.Attr attr = m.attribute((String) segment);
            if (attr == null) {
                return true;
            }
            switch (attr.kind()) {
                case TO_ONE -> {
                    return false;
                }
                case COLLECTION -> {
                    if (attr.element().type().isAnnotationPresent(Entity.class)) {
                        return false;
                    }
                    state = attr;
                }
                case EMBEDDED -> state = attr.target();
                default -> state = attr.basic();
            }
        }
        return true;
    }

    /** {@code $exists} (§4.2): never UNKNOWN. */
    static Clause exists(Presence present, boolean exists) {
        return r -> exists ? present.test(r) : Clause.negate(r, present.test(r));
    }

    /** {@code clause} where the member is there, and UNKNOWN where it is not. */
    static Clause unlessAbsent(Presence present, Clause clause) {
        if (present == null) {
            return clause;
        }
        return r -> r.cb.isTrue(r.cb.<Boolean>selectCase()
                .when(Clause.negate(r, present.test(r)), r.cb.nullLiteral(Boolean.class))
                .otherwise(clause.predicate(r)));
    }

    // -- rendering paths --------------------------------------------------------------------------

    /** The expression at {@code steps[i..]} from {@code from}; an index into a list is a scalar subquery. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Expression<?> walk(Render r, From<?, ?> from, List<Step> steps, int i, Class<?> type, String flag) {
        for (; i < steps.size(); i++) {
            Model.Attr attr = steps.get(i).attr();
            switch (attr.kind()) {
                case EMBEDDED -> {
                    if (i == steps.size() - 1) {
                        return from.get(attr.name());
                    }
                    from = r.join(from, attr.name());
                }
                case TO_ONE -> from = r.join(from, attr.name());
                case BASIC -> {
                    Expression value = from.get(attr.name());
                    if (flag == null) {
                        return value;
                    }
                    // An absent member holds no value, whatever its column does.
                    Expression<Boolean> present = from.get(flag);
                    return r.cb.selectCase().when(r.cb.and(r.cb.isNotNull(present), r.cb.isTrue(present)), value)
                            .otherwise(r.cb.nullLiteral(type));
                }
                case COLLECTION -> {
                    // §3.4: no element at the index is zero values, which is NULL here.
                    int index = steps.get(i + 1).index();
                    Subquery sub = r.query.subquery(type);
                    ListJoin<?, ?> element = correlate(sub, from).joinList(attr.name());
                    Render inner = r.element(sub, element);
                    sub.select(walk(inner, element, steps, i + 2, type, flag));
                    sub.where(r.cb.equal(element.index(), r.bind(index)));
                    return sub;
                }
                default -> throw new IllegalStateException(attr.toString());
            }
        }
        return from;
    }

    /** The {@code From} holding a direct collection, joined in {@code r}'s query. */
    private static From<?, ?> owner(Render r, From<?, ?> from, Plural plural) {
        List<Step> steps = plural.steps();
        for (int i = 0; i < steps.size() - 1; i++) {
            from = r.join(from, steps.get(i).attr().name());
        }
        return from;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static From<?, ?> correlate(Subquery<?> sub, From<?, ?> from) {
        if (from instanceof Root root) {
            return sub.correlate(root);
        }
        if (from instanceof ListJoin join) {
            return sub.correlate(join);
        }
        return sub.correlate((Join) from);
    }

    /** {@code $size}: the collection's length, a number. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    static Basic size(Plural plural) {
        return new Basic(r -> r.cb.size((Expression) owner(r, r.base, plural).get(plural.attr().name())),
                BasicType.integer(), "the size of " + plural.what());
    }

    /** The element of a collection, in a quantifier's scope: {@code r.base} there. */
    static Basic element(Plural plural) {
        return new Basic(r -> r.base, plural.attr().element().basic(), "an element of " + plural.what());
    }

    /**
     * {@code $some} or {@code $every} over a collection: a correlated EXISTS per quantifier, so
     * each chooses its own element (§5.9). Two-valued over elements: only TRUE satisfies (§5.8).
     */
    static Clause quantifier(Plural plural, boolean some, Clause condition) {
        return r -> {
            Subquery<Integer> sub = r.query.subquery(Integer.class);
            From<?, ?> correlated = correlate(sub, r.base);
            From<?, ?> owner = owner(r.element(sub, correlated), correlated, plural);
            Join<?, ?> element = owner.join(plural.attr().name());
            Render inner = r.element(sub, element);
            Predicate satisfied = condition.predicate(inner);
            sub.select(r.cb.literal(1));
            if (some) {
                sub.where(satisfied);
                return r.cb.exists(sub);
            }
            sub.where(Clause.negate(inner, Clause.twoValued(inner, satisfied, false)));
            return Clause.negate(r, r.cb.exists(sub));
        };
    }

    // -- comparisons ------------------------------------------------------------------------------

    private static Problem invalid(String detail, String at) {
        return new Problem(Condition.INVALID_OPERAND, detail, at);
    }

    /** TRUE for a value, UNKNOWN for NULL. */
    static Predicate known(Render r, Expression<?> e) {
        return r.cb.isTrue(r.cb.<Boolean>selectCase().when(r.cb.isNull(e), r.cb.nullLiteral(Boolean.class)).otherwise(r.cb.literal(true)));
    }

    /** FALSE for a value, UNKNOWN for NULL: a comparison no value of the type satisfies. */
    static Clause never(Basic v) {
        return r -> Clause.negate(r, known(r, v.ref().expression(r)));
    }

    /** TRUE for a value, UNKNOWN for NULL: a comparison every value of the type satisfies. */
    static Clause always(Basic v) {
        return r -> known(r, v.ref().expression(r));
    }

    /** {@code $isNull}: UNKNOWN where the member is not there (§4.2). */
    static Clause isNull(Basic v, boolean isNull) {
        return unlessAbsent(v.present(), r -> isNull ? r.cb.isNull(v.ref().expression(r)) : r.cb.isNotNull(v.ref().expression(r)));
    }

    /** {@code $isNull} on an embeddable or an association. */
    static Clause isNull(Composite v, boolean isNull) {
        return unlessAbsent(v.present(), r -> isNull ? r.cb.isNull(v.ref().expression(r)) : r.cb.isNotNull(v.ref().expression(r)));
    }

    /** {@code $eq} with a non-null operand of the attribute's class. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    static Clause equal(Basic v, JsonNode operand, String at) {
        BasicType type = v.type();
        switch (type.sort) {
            case ENUM:
                return enumMatching(v, name -> name.equals(operand.asString()), operand.asString(), at);
            case INTEGRAL: {
                BigDecimal d = operand.decimalValue();
                if (!whole(d) || outOfRange(type, d)) {
                    return never(v);
                }
                Object value = type.integral(d);
                return r -> r.cb.equal(v.ref().expression(r), value);
            }
            default: {
                Object value = convert(v, operand, at);
                return r -> r.cb.equal(v.ref().expression(r), value);
            }
        }
    }

    /** {@code $gt} and friends with an operand of the attribute's class. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    static Clause order(Basic v, String op, JsonNode operand, String at) {
        BasicType type = v.type();
        if (type.sort == BasicType.Sort.ENUM) {
            String bound = operand.asString();
            return enumMatching(v, name -> compare(op, codePointCompare(name, bound)), null, at);
        }
        if (type.sort == BasicType.Sort.BOOLEAN) {
            return Clause.UNKNOWN; // unreachable: a boolean operand is not ordered
        }
        if (type.sort == BasicType.Sort.INTEGRAL) {
            BigDecimal d = operand.decimalValue();
            // x > 2.5 is x > 2 for an integer x; x >= 2.5 is x >= 3, and so on.
            BigDecimal bound = switch (op) {
                case "$gt", "$lte" -> d.setScale(0, RoundingMode.FLOOR);
                default -> d.setScale(0, RoundingMode.CEILING);
            };
            BigDecimal[] range = type.range();
            boolean upward = op.equals("$gt") || op.equals("$gte");
            if (range != null && bound.compareTo(range[1]) > 0) {
                return upward ? never(v) : always(v);
            }
            if (range != null && bound.compareTo(range[0]) < 0) {
                return upward ? always(v) : never(v);
            }
            Comparable value = (Comparable) type.integral(bound);
            return r -> ordered(r, op, (Expression) v.ref().expression(r), value);
        }
        Comparable value = (Comparable) convert(v, operand, at);
        if (type.sort == BasicType.Sort.STRING) {
            return r -> ordered(r, op, collated(r, (Expression<String>) v.ref().expression(r)), value);
        }
        return r -> ordered(r, op, (Expression) v.ref().expression(r), value);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Predicate ordered(Render r, String op, Expression e, Comparable value) {
        return switch (op) {
            case "$gt" -> r.cb.greaterThan(e, value);
            case "$gte" -> r.cb.greaterThanOrEqualTo(e, value);
            case "$lt" -> r.cb.lessThan(e, value);
            default -> r.cb.lessThanOrEqualTo(e, value);
        };
    }

    /** §5.2: strings by code point, which is the "C" collation's order, whatever the column's. */
    private static Expression<String> collated(Render r, Expression<String> e) {
        return r.cb.sql("(? COLLATE \"C\")", String.class, e);
    }

    /** The operand as a value of the attribute's type, or {@code invalid-operand}. */
    private static Object convert(Basic v, JsonNode operand, String at) {
        BasicType type = v.type();
        switch (type.sort) {
            case STRING:
                return operand.asString();
            case DATE:
            case DATE_TIME:
            case INSTANT: {
                Object value = type.temporal(operand.asString());
                if (value == null) {
                    String format = type.sort == BasicType.Sort.DATE ? "an RFC 3339 full-date" : "an RFC 3339 date-time";
                    throw new Problem(Condition.INVALID_OPERAND, v.what() + " is " + format + "; got " + operand + ".", at,
                            Map.of("accepted", Map.of("type", "string", "format", type.sort == BasicType.Sort.DATE ? "date" : "date-time")));
                }
                return value;
            }
            case DECIMAL:
                return operand.decimalValue();
            case FLOATING:
                return type.floating(operand.decimalValue());
            case BOOLEAN:
                return operand.asBoolean();
            default:
                throw new IllegalStateException(type.sort.toString());
        }
    }

    // -- strings (§5.5, §5.6) ---------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    static Clause like(Basic v, String pattern, boolean fold, String at) {
        if (v.type().sort == BasicType.Sort.ENUM) {
            java.util.regex.Pattern regex = Likes.regex(pattern, fold);
            return enumMatching(v, name -> regex.matcher(name).matches(), null, at);
        }
        return r -> {
            Expression<String> e = (Expression<String>) v.ref().expression(r);
            // PostgreSQL's LIKE is case-sensitive, and ILIKE folds case as the database's LC_CTYPE does.
            return fold ? r.cb.ilike(e, r.bind(pattern), '\\') : r.cb.like(e, r.bind(pattern), '\\');
        };
    }

    /** {@code $startsWith}, {@code $endsWith}, {@code $contains}: literal and case-sensitive. */
    @SuppressWarnings("unchecked")
    static Clause substring(Basic v, String op, String text, String at) {
        if (v.type().sort == BasicType.Sort.ENUM) {
            java.util.function.Predicate<String> test = switch (op) {
                case "$startsWith" -> name -> name.startsWith(text);
                case "$endsWith" -> name -> name.endsWith(text);
                default -> name -> name.contains(text);
            };
            return enumMatching(v, test, null, at);
        }
        if (text.isEmpty()) {
            return always(v); // TRUE for any string, UNKNOWN for NULL
        }
        int length = text.codePointCount(0, text.length());
        return r -> {
            Expression<String> e = (Expression<String>) v.ref().expression(r);
            return switch (op) {
                case "$startsWith" -> r.cb.equal(r.cb.locate(e, r.bind(text)), r.bind(1));
                case "$endsWith" -> r.cb.equal(r.cb.right(e, r.bind(length)), r.bind(text));
                default -> r.cb.greaterThan(r.cb.locate(e, r.bind(text)), r.bind(0));
            };
        };
    }

    // -- enums ------------------------------------------------------------------------------------

    /**
     * An enum attribute, as the set of its constants whose names satisfy {@code test}, evaluated
     * here rather than in SQL so that it holds whether the enum is stored by name or by ordinal.
     * {@code exact} is an operand that has to name a constant, for {@code $eq}.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Clause enumMatching(Basic v, java.util.function.Predicate<String> test, String exact, String at) {
        BasicType type = v.type();
        if (exact != null && type.constant(exact) == null) {
            throw new Problem(Condition.INVALID_OPERAND, v.what() + " is one of " + String.join(", ", type.constants())
                    + "; got \"" + exact + "\".", at, Map.of("accepted", type.constants()));
        }
        List<Object> matching = new ArrayList<>();
        for (String name : type.constants()) {
            if (test.test(name)) {
                matching.add(type.constant(name));
            }
        }
        if (matching.isEmpty()) {
            return never(v);
        }
        if (matching.size() == type.constants().size()) {
            return always(v);
        }
        return r -> {
            Expression e = v.ref().expression(r);
            if (matching.size() == 1) {
                return r.cb.equal(e, matching.get(0));
            }
            var in = r.cb.in(e);
            for (Object constant : matching) {
                in = in.value(constant);
            }
            return in;
        };
    }

    // -- numbers and strings ----------------------------------------------------------------------

    private static boolean whole(BigDecimal d) {
        return d.signum() == 0 || d.stripTrailingZeros().scale() <= 0;
    }

    private static boolean outOfRange(BasicType type, BigDecimal d) {
        BigDecimal[] range = type.range();
        return range != null && (d.compareTo(range[0]) < 0 || d.compareTo(range[1]) > 0);
    }

    private static boolean compare(String op, int c) {
        return switch (op) {
            case "$gt" -> c > 0;
            case "$gte" -> c >= 0;
            case "$lt" -> c < 0;
            default -> c <= 0;
        };
    }

    /** §5.2: Unicode code point order. {@link String#compareTo} compares UTF-16 units, which differs above U+FFFF. */
    static int codePointCompare(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            int ca = a.codePointAt(i);
            int cb = b.codePointAt(j);
            if (ca != cb) {
                return Integer.compare(ca, cb);
            }
            i += Character.charCount(ca);
            j += Character.charCount(cb);
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }
}

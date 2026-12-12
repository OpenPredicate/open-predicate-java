package tech.openpredicate.jpa;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The Java type of a typed attribute, and the JSON class (§4.3) a filter sees it as.
 *
 * <ul>
 *   <li>{@code String} is a string.
 *   <li>An enum is a string, by {@link Enum#name()}. An operand that names no constant is outside
 *       the field's domain, so {@code invalid-operand}.
 *   <li>{@code LocalDate}, {@code OffsetDateTime} and {@code Instant} are strings in RFC 3339
 *       form. The operand is parsed into the attribute's type at the boundary (§4.3), so they
 *       compare chronologically; an operand that is not a date is {@code invalid-operand}.
 *   <li>The primitive numbers, their wrappers, {@code BigInteger} and {@code BigDecimal} are
 *       numbers.
 *   <li>{@code boolean} and {@code Boolean} are booleans.
 * </ul>
 */
final class BasicType {

    enum Sort { STRING, ENUM, INTEGRAL, DECIMAL, FLOATING, BOOLEAN, DATE, DATE_TIME, INSTANT }

    private static final Pattern FULL_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern DATE_TIME = Pattern.compile(
            "\\d{4}-\\d{2}-\\d{2}[Tt]\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?([Zz]|[+-]\\d{2}:\\d{2})");
    private static final DateTimeFormatter RFC_3339 = new DateTimeFormatterBuilder()
            .parseCaseInsensitive()
            .append(DateTimeFormatter.ISO_LOCAL_DATE)
            .appendLiteral('T')
            .append(DateTimeFormatter.ISO_LOCAL_TIME)
            .appendOffset("+HH:MM", "Z")
            .toFormatter()
            .withResolverStyle(ResolverStyle.STRICT)
            .withChronology(java.time.chrono.IsoChronology.INSTANCE);

    final Class<?> javaType;
    final Sort sort;

    private BasicType(Class<?> javaType, Sort sort) {
        this.javaType = javaType;
        this.sort = sort;
    }

    /** The type of an attribute declared as {@code type}, or null if it is not one of these. */
    static BasicType of(Class<?> type) {
        Class<?> t = box(type);
        Sort sort;
        if (t == String.class) {
            sort = Sort.STRING;
        } else if (t.isEnum()) {
            sort = Sort.ENUM;
        } else if (t == Long.class || t == Integer.class || t == Short.class || t == Byte.class || t == BigInteger.class) {
            sort = Sort.INTEGRAL;
        } else if (t == BigDecimal.class) {
            sort = Sort.DECIMAL;
        } else if (t == Double.class || t == Float.class) {
            sort = Sort.FLOATING;
        } else if (t == Boolean.class) {
            sort = Sort.BOOLEAN;
        } else if (t == LocalDate.class) {
            sort = Sort.DATE;
        } else if (t == OffsetDateTime.class) {
            sort = Sort.DATE_TIME;
        } else if (t == Instant.class) {
            sort = Sort.INSTANT;
        } else {
            return null;
        }
        return new BasicType(t, sort);
    }

    static BasicType integer() {
        return new BasicType(Integer.class, Sort.INTEGRAL);
    }

    /** The §4.3 class a filter sees this attribute as. */
    String klass() {
        return switch (sort) {
            case STRING, ENUM, DATE, DATE_TIME, INSTANT -> "string";
            case INTEGRAL, DECIMAL, FLOATING -> "number";
            case BOOLEAN -> "boolean";
        };
    }

    boolean temporal() {
        return sort == Sort.DATE || sort == Sort.DATE_TIME || sort == Sort.INSTANT;
    }

    List<String> constants() {
        return Arrays.stream(javaType.getEnumConstants()).map(c -> ((Enum<?>) c).name()).toList();
    }

    Object constant(String name) {
        for (Object c : javaType.getEnumConstants()) {
            if (((Enum<?>) c).name().equals(name)) {
                return c;
            }
        }
        return null;
    }

    /** A string operand as a value of a temporal type, or null if it is not one. */
    Object temporal(String text) {
        try {
            switch (sort) {
                case DATE:
                    return FULL_DATE.matcher(text).matches()
                            ? LocalDate.parse(text, DateTimeFormatter.ISO_LOCAL_DATE.withResolverStyle(ResolverStyle.STRICT)
                                    .withChronology(java.time.chrono.IsoChronology.INSTANCE))
                            : null;
                case DATE_TIME:
                    return DATE_TIME.matcher(text).matches() ? OffsetDateTime.parse(text, RFC_3339) : null;
                case INSTANT:
                    return DATE_TIME.matcher(text).matches() ? OffsetDateTime.parse(text, RFC_3339).toInstant() : null;
                default:
                    throw new IllegalStateException(sort + " is not temporal");
            }
        } catch (DateTimeParseException notADate) {
            return null;
        }
    }

    /** The range of an integral type, or null for {@code BigInteger}. */
    BigDecimal[] range() {
        if (javaType == Long.class) {
            return new BigDecimal[] {BigDecimal.valueOf(Long.MIN_VALUE), BigDecimal.valueOf(Long.MAX_VALUE)};
        }
        if (javaType == Integer.class) {
            return new BigDecimal[] {BigDecimal.valueOf(Integer.MIN_VALUE), BigDecimal.valueOf(Integer.MAX_VALUE)};
        }
        if (javaType == Short.class) {
            return new BigDecimal[] {BigDecimal.valueOf(Short.MIN_VALUE), BigDecimal.valueOf(Short.MAX_VALUE)};
        }
        if (javaType == Byte.class) {
            return new BigDecimal[] {BigDecimal.valueOf(Byte.MIN_VALUE), BigDecimal.valueOf(Byte.MAX_VALUE)};
        }
        return null;
    }

    /** An integral value of this type. */
    Object integral(BigDecimal whole) {
        if (javaType == Long.class) {
            return whole.longValueExact();
        }
        if (javaType == Integer.class) {
            return whole.intValueExact();
        }
        if (javaType == Short.class) {
            return whole.shortValueExact();
        }
        if (javaType == Byte.class) {
            return whole.byteValueExact();
        }
        return whole.toBigIntegerExact();
    }

    Object floating(BigDecimal value) {
        return javaType == Float.class ? (Object) value.floatValue() : (Object) value.doubleValue();
    }

    private static Class<?> box(Class<?> type) {
        if (!type.isPrimitive()) {
            return type;
        }
        if (type == int.class) {
            return Integer.class;
        }
        if (type == long.class) {
            return Long.class;
        }
        if (type == short.class) {
            return Short.class;
        }
        if (type == byte.class) {
            return Byte.class;
        }
        if (type == double.class) {
            return Double.class;
        }
        if (type == float.class) {
            return Float.class;
        }
        if (type == boolean.class) {
            return Boolean.class;
        }
        return type;
    }
}

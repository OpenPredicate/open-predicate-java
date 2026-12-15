package tech.openpredicate.jpa;

import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Transient;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The persistent attributes of an entity, read from its annotations by reflection, so that a
 * filter can be checked against them without a running {@code EntityManagerFactory}.
 *
 * <p>An attribute is a non-static, non-{@code transient} field without {@code @Transient}, on the
 * class or on a {@code @MappedSuperclass} or {@code @Entity} above it; a property accessor
 * ({@code getX}, {@code isX}) is used when there is no such field. Its kind comes from the
 * Jakarta Persistence annotations: {@code @Embedded}, {@code @EmbeddedId} or an {@code @Embeddable}
 * type is an embeddable; {@code @ManyToOne} and {@code @OneToOne} an association to one entity;
 * {@code @ElementCollection}, {@code @OneToMany} and {@code @ManyToMany} a collection, whose
 * element type is the collection's type argument (or the annotation's {@code targetClass} /
 * {@code targetEntity}); anything else a basic attribute. Mappings declared only in
 * {@code orm.xml} are not seen.
 */
final class Model {

    enum Kind { BASIC, EMBEDDED, TO_ONE, COLLECTION, MAP, UNSUPPORTED }

    /** What a collection holds. */
    record Element(Class<?> type, BasicType basic, Managed managed) {}

    /** One persistent attribute. {@code basic} is null unless BASIC; {@code target} for EMBEDDED and TO_ONE. */
    record Attr(String name, Kind kind, Class<?> type, BasicType basic, Managed target, Element element, boolean ordered) {}

    private static final Map<Class<?>, Managed> MANAGED = new ConcurrentHashMap<>();

    private Model() {}

    static Managed managed(Class<?> type) {
        return MANAGED.computeIfAbsent(type, Managed::new);
    }

    /** An entity or embeddable type. Attributes are read on first use, so cyclic associations are fine. */
    static final class Managed {
        final Class<?> type;
        private final Map<String, Optional<Attr>> attributes = new ConcurrentHashMap<>();

        private Managed(Class<?> type) {
            this.type = type;
        }

        /** The attribute named {@code name}, or null. */
        Attr attribute(String name) {
            return attributes.computeIfAbsent(name, n -> Optional.ofNullable(read(type, n))).orElse(null);
        }

        /** The names of its persistent attributes that are fields; one that is only a property is not listed. */
        List<String> names() {
            List<String> out = new ArrayList<>();
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                if (c != type && !c.isAnnotationPresent(MappedSuperclass.class) && !c.isAnnotationPresent(Entity.class)) {
                    continue;
                }
                for (Field field : c.getDeclaredFields()) {
                    if (!field.isSynthetic() && !out.contains(field.getName()) && attribute(field.getName()) != null) {
                        out.add(field.getName());
                    }
                }
            }
            return out;
        }

        @Override
        public String toString() {
            return type.getSimpleName();
        }
    }

    private static Attr read(Class<?> owner, String name) {
        AnnotatedElement member = null;
        Class<?> type = null;
        Type generic = null;
        for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
            if (c != owner && !c.isAnnotationPresent(MappedSuperclass.class) && !c.isAnnotationPresent(Entity.class)) {
                continue;
            }
            try {
                Field field = c.getDeclaredField(name);
                int modifiers = field.getModifiers();
                if (Modifier.isStatic(modifiers) || Modifier.isTransient(modifiers) || field.isAnnotationPresent(Transient.class)) {
                    return null;
                }
                member = field;
                type = field.getType();
                generic = field.getGenericType();
                break;
            } catch (NoSuchFieldException absent) {
                // a property, or a superclass's
            }
        }
        if (member == null) {
            Method getter = getter(owner, name);
            if (getter == null || getter.isAnnotationPresent(Transient.class)) {
                return null;
            }
            member = getter;
            type = getter.getReturnType();
            generic = getter.getGenericReturnType();
        }

        if (member.isAnnotationPresent(Embedded.class) || member.isAnnotationPresent(EmbeddedId.class)
                || type.isAnnotationPresent(Embeddable.class)) {
            return new Attr(name, Kind.EMBEDDED, type, null, managed(type), null, false);
        }
        if (member.isAnnotationPresent(ManyToOne.class) || member.isAnnotationPresent(OneToOne.class)) {
            Class<?> target = type;
            ManyToOne manyToOne = member.getAnnotation(ManyToOne.class);
            OneToOne oneToOne = member.getAnnotation(OneToOne.class);
            if (manyToOne != null && manyToOne.targetEntity() != void.class) {
                target = manyToOne.targetEntity();
            } else if (oneToOne != null && oneToOne.targetEntity() != void.class) {
                target = oneToOne.targetEntity();
            }
            return new Attr(name, Kind.TO_ONE, target, null, managed(target), null, false);
        }
        if (Map.class.isAssignableFrom(type)) {
            return new Attr(name, Kind.MAP, type, null, null, null, false);
        }
        boolean collection = member.isAnnotationPresent(ElementCollection.class) || member.isAnnotationPresent(OneToMany.class)
                || member.isAnnotationPresent(ManyToMany.class);
        if (collection || Collection.class.isAssignableFrom(type)) {
            Class<?> elementType = elementType(member, generic);
            if (elementType == null) {
                return new Attr(name, Kind.UNSUPPORTED, type, null, null, null, false);
            }
            boolean ordered = java.util.List.class.isAssignableFrom(type) && member.isAnnotationPresent(OrderColumn.class);
            Element element;
            if (elementType.isAnnotationPresent(Embeddable.class) || elementType.isAnnotationPresent(Entity.class)) {
                element = new Element(elementType, null, managed(elementType));
            } else {
                BasicType basic = BasicType.of(elementType);
                if (basic == null) {
                    return new Attr(name, Kind.UNSUPPORTED, type, null, null, null, false);
                }
                element = new Element(elementType, basic, null);
            }
            return new Attr(name, Kind.COLLECTION, type, null, null, element, ordered);
        }
        BasicType basic = BasicType.of(type);
        return basic == null
                ? new Attr(name, Kind.UNSUPPORTED, type, null, null, null, false)
                : new Attr(name, Kind.BASIC, type, basic, null, null, false);
    }

    private static Class<?> elementType(AnnotatedElement member, Type generic) {
        ElementCollection elementCollection = member.getAnnotation(ElementCollection.class);
        if (elementCollection != null && elementCollection.targetClass() != void.class) {
            return elementCollection.targetClass();
        }
        OneToMany oneToMany = member.getAnnotation(OneToMany.class);
        if (oneToMany != null && oneToMany.targetEntity() != void.class) {
            return oneToMany.targetEntity();
        }
        ManyToMany manyToMany = member.getAnnotation(ManyToMany.class);
        if (manyToMany != null && manyToMany.targetEntity() != void.class) {
            return manyToMany.targetEntity();
        }
        if (generic instanceof ParameterizedType parameterized && parameterized.getActualTypeArguments().length == 1
                && parameterized.getActualTypeArguments()[0] instanceof Class<?> argument) {
            return argument;
        }
        return null;
    }

    private static Method getter(Class<?> owner, String name) {
        if (name.isEmpty()) {
            return null;
        }
        String suffix = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        for (String prefix : new String[] {"get", "is"}) {
            try {
                Method method = owner.getMethod(prefix + suffix);
                if (!Modifier.isStatic(method.getModifiers()) && method.getReturnType() != void.class
                        && method.getDeclaringClass() != Object.class) {
                    return method;
                }
            } catch (NoSuchMethodException absent) {
                // try the next
            }
        }
        return null;
    }
}

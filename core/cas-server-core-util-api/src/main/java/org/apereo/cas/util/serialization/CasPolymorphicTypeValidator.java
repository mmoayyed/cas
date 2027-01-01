package org.apereo.cas.util.serialization;

import module java.base;
import org.apereo.cas.CentralAuthenticationService;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.springframework.util.LinkedCaseInsensitiveMap;
import org.springframework.util.LinkedMultiValueMap;
import tools.jackson.databind.DatabindContext;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.jsontype.PolymorphicTypeValidator;

/**
 * Decides which classes CAS creates when JSON names the class of a value, as it does for values whose declared type is
 * not final when default typing is on.
 * <p>
 * Where the declared type is a CAS type, or a type of a library CAS stores (pac4j, OpenSAML, Nimbus), any
 * class the JSON names is accepted, as long as Jackson finds it to be a subtype, so implementations of CAS types by
 * adopters keep working. Where the declared type is a JDK type, such as an object, a serializable value, a number or a
 * collection or map, the named class itself must be one of:
 * <ul>
 *     <li>a CAS class, or a class that extends or implements a CAS type;</li>
 *     <li>a class of those libraries, or a JSON object or array of the parsers attribute values come from;</li>
 *     <li>a JDK value type (strings, numbers, booleans, characters, dates and times, identifiers, locales) or a
 *     JDK collection or map;</li>
 *     <li>an exception or error, such as the failures an authentication records;</li>
 *     <li>an enum outside the JDK, or an array of any of these;</li>
 *     <li>a class annotated with {@link CasSerializable}, or with its own deserializer;</li>
 *     <li>a class or package listed by a {@link JacksonObjectMapperCustomizer}; JDK classes can only be listed one by
 *     one, by their names.</li>
 * </ul>
 * Any other class is refused before it is created, and a JDK class that is not listed, and is not named as an
 * exception or error, is refused by its name, before it is loaded.
 * <p>
 * Customizers that are beans only apply to mappers built once the application context is available; mappers built
 * earlier, as static fields often are, only see customizers registered with the service loader. The annotation applies
 * everywhere.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
public class CasPolymorphicTypeValidator extends PolymorphicTypeValidator.Base {
    @Serial
    private static final long serialVersionUID = 2915476317383862144L;

    private static final List<String> TRUSTED_PACKAGES = List.of(
        CentralAuthenticationService.NAMESPACE,
        "org.apereo.inspektr.",
        "com.nimbusds.",
        "org.pac4j.",
        "org.opensaml.");

    private static final List<String> JDK_PACKAGES = List.of("java.", "javax.", "jdk.", "sun.", "com.sun.");

    private static final List<String> JDK_ALLOWED_PACKAGES = List.of(ZonedDateTime.class.getPackageName() + '.');

    private static final List<String> JDK_ALLOWED_PREFIXES = List.of(
        "java.util.ImmutableCollections$",
        Collections.class.getName() + "$Unmodifiable",
        Collections.class.getName() + "$Singleton",
        Collections.class.getName() + "$Empty",
        Collections.class.getName() + "$Synchronized",
        Collections.class.getName() + "$CheckedRandomAccessList",
        Collections.class.getName() + "$CheckedList",
        Collections.class.getName() + "$CheckedSet",
        Collections.class.getName() + "$CheckedMap");

    private static final Set<String> JDK_ALLOWED_CLASSES = Stream.concat(
        Stream.of(
            Object.class,
            String.class,
            Boolean.class,
            Character.class,
            Byte.class,
            Short.class,
            Integer.class,
            Long.class,
            Float.class,
            Double.class,
            Number.class,
            CharSequence.class,
            BigInteger.class,
            BigDecimal.class,
            URI.class,
            UUID.class,
            Locale.class,
            Date.class,
            Currency.class,
            Optional.class,
            OptionalInt.class,
            OptionalLong.class,
            OptionalDouble.class,
            Pattern.class,
            java.sql.Date.class,
            java.sql.Time.class,
            java.sql.Timestamp.class,
            Collection.class,
            List.class,
            Set.class,
            SortedSet.class,
            NavigableSet.class,
            Queue.class,
            Deque.class,
            Map.class,
            SortedMap.class,
            NavigableMap.class,
            ArrayList.class,
            LinkedList.class,
            Vector.class,
            ArrayDeque.class,
            PriorityQueue.class,
            HashSet.class,
            LinkedHashSet.class,
            TreeSet.class,
            EnumSet.class,
            HashMap.class,
            LinkedHashMap.class,
            TreeMap.class,
            EnumMap.class,
            Hashtable.class,
            Properties.class,
            ConcurrentHashMap.class,
            ConcurrentSkipListMap.class,
            ConcurrentSkipListSet.class,
            CopyOnWriteArrayList.class,
            CopyOnWriteArraySet.class,
            ConcurrentLinkedQueue.class,
            ConcurrentLinkedDeque.class,
            LinkedBlockingQueue.class,
            AtomicBoolean.class,
            AtomicInteger.class,
            AtomicLong.class)
            .map(Class::getName),
        Stream.of("java.util.RegularEnumSet", "java.util.JumboEnumSet", "java.util.Arrays$ArrayList"))
        .collect(Collectors.toUnmodifiableSet());

    private static final Set<String> LIBRARY_ALLOWED_CLASSES = Stream.concat(
        Stream.of(LinkedCaseInsensitiveMap.class, LinkedMultiValueMap.class).map(Class::getName),
        Stream.of("net.minidev.json.JSONObject", "net.minidev.json.JSONArray"))
        .collect(Collectors.toUnmodifiableSet());

    private static final int MAXIMUM_LOGGED_NAME_LENGTH = 256;

    private static final ClassValue<Boolean> CAS_TYPES = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return isOrExtendsCasType(type);
        }
    };

    private final Set<String> allowedClasses;

    private final List<String> allowedPackages;

    public CasPolymorphicTypeValidator(final Collection<String> allowedTypes) {
        val entries = allowedTypes.stream().filter(Objects::nonNull).map(String::strip).filter(Predicate.not(String::isEmpty)).toList();
        this.allowedClasses = entries.stream().filter(entry -> !(!entry.isEmpty() && entry.charAt(entry.length() - 1) == '.')).collect(Collectors.toUnmodifiableSet());
        this.allowedPackages = entries.stream()
            .filter(entry -> !entry.isEmpty() && entry.charAt(entry.length() - 1) == '.')
            .filter(entry -> {
                val jdk = JDK_PACKAGES.stream().anyMatch(prefix -> entry.startsWith(prefix) || prefix.startsWith(entry));
                if (jdk) {
                    LOGGER.warn("Ignoring [{}] in the classes allowed in polymorphic JSON: JDK classes can only be listed by their names", entry);
                }
                return !jdk;
            })
            .toList();
    }

    /**
     * A validator for the classes the given customizers list, besides those CAS accepts on its own.
     *
     * @param customizers the customizers
     * @return the validator
     */
    public static CasPolymorphicTypeValidator from(final Collection<JacksonObjectMapperCustomizer> customizers) {
        return new CasPolymorphicTypeValidator(customizers.stream()
            .map(JacksonObjectMapperCustomizer::getAllowedPolymorphicTypes)
            .filter(Objects::nonNull)
            .flatMap(Collection::stream)
            .toList());
    }

    @Override
    public Validity validateBaseType(final DatabindContext context, final JavaType baseType) {
        val name = baseType.getRawClass().getName();
        return !startsWithAny(name, JDK_PACKAGES) && startsWithAny(name, TRUSTED_PACKAGES)
            ? Validity.ALLOWED
            : Validity.INDETERMINATE;
    }

    @Override
    public Validity validateSubClassName(final DatabindContext context, final JavaType baseType, final String subClassName) {
        if (!subClassName.isEmpty() && subClassName.charAt(0) == '[') {
            return Validity.INDETERMINATE;
        }
        if (isAllowedJdkClass(subClassName) || allowedClasses.contains(subClassName)) {
            return Validity.ALLOWED;
        }
        if (startsWithAny(subClassName, JDK_PACKAGES)) {
            return subClassName.endsWith("Exception") || subClassName.endsWith("Error")
                ? Validity.INDETERMINATE
                : refuse(baseType, subClassName);
        }
        return startsWithAny(subClassName, TRUSTED_PACKAGES) || LIBRARY_ALLOWED_CLASSES.contains(subClassName) || isListed(subClassName)
            ? Validity.ALLOWED
            : Validity.INDETERMINATE;
    }

    @Override
    public Validity validateSubType(final DatabindContext context, final JavaType baseType, final JavaType subType) {
        var type = subType.getRawClass();
        while (type.isArray()) {
            type = type.getComponentType();
        }
        return isAllowed(type) ? Validity.ALLOWED : refuse(baseType, subType.getRawClass().getName());
    }

    private boolean isAllowed(final Class<?> type) {
        val name = type.getName();
        if (type.isPrimitive() || isAllowedJdkClass(name) || allowedClasses.contains(name) || Throwable.class.isAssignableFrom(type)) {
            return true;
        }
        if (startsWithAny(name, JDK_PACKAGES)) {
            return false;
        }
        return type.isEnum()
            || Enum.class.isAssignableFrom(type)
            || startsWithAny(name, TRUSTED_PACKAGES)
            || LIBRARY_ALLOWED_CLASSES.contains(name)
            || isListed(name)
            || type.isAnnotationPresent(CasSerializable.class)
            || hasOwnDeserializer(type)
            || CAS_TYPES.get(type);
    }

    private boolean isListed(final String name) {
        return allowedClasses.contains(name) || startsWithAny(name, allowedPackages);
    }

    private static boolean isAllowedJdkClass(final String name) {
        return JDK_ALLOWED_CLASSES.contains(name)
            || startsWithAny(name, JDK_ALLOWED_PACKAGES)
            || startsWithAny(name, JDK_ALLOWED_PREFIXES);
    }

    private static boolean hasOwnDeserializer(final Class<?> type) {
        val annotation = type.getAnnotation(JsonDeserialize.class);
        return annotation != null && !Objects.equals(annotation.using(), ValueDeserializer.None.class);
    }

    private static boolean isOrExtendsCasType(final Class<?> type) {
        if (type == null || type.equals(Object.class)) {
            return false;
        }
        if (type.getName().startsWith(CentralAuthenticationService.NAMESPACE)) {
            return true;
        }
        return isOrExtendsCasType(type.getSuperclass())
            || Arrays.stream(type.getInterfaces()).anyMatch(CasPolymorphicTypeValidator::isOrExtendsCasType);
    }

    private static boolean startsWithAny(final String name, final List<String> prefixes) {
        return prefixes.stream().anyMatch(name::startsWith);
    }

    private static Validity refuse(final JavaType baseType, final String className) {
        val loggedName = StringUtils.abbreviate(className.replaceAll("[^\\w.$\\[;]", "_"), MAXIMUM_LOGGED_NAME_LENGTH);
        LOGGER.warn("Refusing to read [{}] as [{}] from JSON. If this class is meant to be read here, annotate it with @[{}] "
                + "or list it with a [{}]", loggedName, baseType.getRawClass().getName(),
            CasSerializable.class.getSimpleName(), JacksonObjectMapperCustomizer.class.getSimpleName());
        return Validity.DENIED;
    }
}

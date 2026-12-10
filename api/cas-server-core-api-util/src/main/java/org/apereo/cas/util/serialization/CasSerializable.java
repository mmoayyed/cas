package org.apereo.cas.util.serialization;

import module java.base;

/**
 * Marks a class that CAS may read back from JSON where the declared type is a general one, such as an object, a
 * serializable value or the element of a collection or map, and the JSON names the class to create. CAS reads its own
 * classes, classes that extend or implement them and a small set of JDK value and collection types in such places;
 * any other class must carry this annotation, or be listed by a {@link JacksonObjectMapperCustomizer}, to be read.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface CasSerializable {
}

package org.apereo.cas.util.serialization;

import module java.base;
import org.springframework.core.Ordered;
import tools.jackson.databind.cfg.MapperBuilder;

/**
 * This is {@link JacksonObjectMapperCustomizer}.
 *
 * @author Misagh Moayyed
 * @since 6.6.0
 */
public interface JacksonObjectMapperCustomizer extends Ordered {
    
    /**
     * Get injectable values from this customer to ultimately
     * collect and stuff into the mapper itself.
     *
     * @return the map
     */
    default Map<String, ?> getInjectableValues() {
        return new HashMap<>();
    }

    /**
     * Customize the mapper.
     *
     * @param objectMapper the object mapper
     */
    default MapperBuilder customize(final MapperBuilder<?, ?> objectMapper) {
        return objectMapper;
    }

    /**
     * Classes that may be read back from JSON where the declared type is a general one, such as an object, a
     * serializable value or the element of a collection or map, and the JSON names the class to create. Each entry is
     * a fully qualified class name, or a package name ending with a dot to allow every class in that package and its
     * subpackages; JDK classes can only be listed by their names. CAS classes and classes that extend or implement
     * them need not be listed; see also {@link CasSerializable}. A customizer that is a bean only applies to mappers
     * built once the application context is available; register it with the service loader, or annotate the class,
     * for mappers built earlier.
     *
     * @return the class names and package prefixes
     */
    default Collection<String> getAllowedPolymorphicTypes() {
        return List.of();
    }

    @Override
    default int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    /**
     * Mapped injectable values.
     *
     * @param injectables the injectables
     * @return the jackson object mapper customizer
     */
    static JacksonObjectMapperCustomizer mappedInjectableValues(final Map<String, ?> injectables) {
        return new JacksonObjectMapperCustomizer() {
            @Override
            public Map<String, ?> getInjectableValues() {
                return injectables;
            }
        };
    }
}

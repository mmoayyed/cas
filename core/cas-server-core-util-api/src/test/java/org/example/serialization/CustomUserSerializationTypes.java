package org.example.serialization;

import module java.base;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;
import org.apereo.cas.util.serialization.CasSerializable;
import org.apereo.cas.util.serialization.JacksonObjectMapperCustomizer;

/**
 * Classes of an adopter, outside the CAS packages, read back as polymorphic values.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
public final class CustomUserSerializationTypes {
    private CustomUserSerializationTypes() {
    }

    /**
     * A class that neither CAS nor the adopter vouches for.
     */
    @Getter
    @Setter
    @Accessors(chain = true)
    public static class Unlisted {
        private String name;
    }

    /**
     * A class the adopter marks as readable.
     */
    @Getter
    @Setter
    @Accessors(chain = true)
    @CasSerializable
    public static class Annotated {
        private String name;
    }

    /**
     * A class the adopter lists through a customizer.
     */
    @Getter
    @Setter
    @Accessors(chain = true)
    public static class Listed {
        private String name;
    }

    /**
     * A class that implements a CAS type.
     */
    @Getter
    @Setter
    @Accessors(chain = true)
    public static class ImplementsCasType implements JacksonObjectMapperCustomizer {
        private String name;
    }
}

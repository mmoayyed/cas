package org.apereo.cas.util.serialization;

import module java.base;
import org.apereo.cas.test.CasTestExtension;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.Accessors;
import lombok.val;
import org.example.serialization.CustomUserSerializationTypes;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.context.support.StaticApplicationContext;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.exc.InvalidTypeIdException;
import tools.jackson.databind.type.TypeFactory;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link CasPolymorphicTypeValidatorTests}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Tag("Utility")
@ExtendWith(CasTestExtension.class)
class CasPolymorphicTypeValidatorTests {

    private static ObjectMapper mapper() {
        val customizer = new JacksonObjectMapperCustomizer() {
            @Override
            public Collection<String> getAllowedPolymorphicTypes() {
                return List.of(CustomUserSerializationTypes.Listed.class.getName());
            }
        };
        val applicationContext = new StaticApplicationContext();
        applicationContext.getBeanFactory().registerSingleton("adopterCustomizer", customizer);
        applicationContext.refresh();
        return JacksonObjectMapperFactory.builder()
            .defaultTypingEnabled(true)
            .applicationContext(applicationContext)
            .build()
            .toObjectMapper();
    }

    private static Object roundTrip(final ObjectMapper mapper, final Object value) {
        val json = mapper.writeValueAsString(new Holder().setValue(value));
        return mapper.readValue(json, Holder.class).getValue();
    }

    @Test
    void verifyJdkValuesAndCollections() {
        val mapper = mapper();
        val values = List.of(
            "text", 10L, 2.5D, true, new BigDecimal("1.25"), UUID.randomUUID(), Locale.CANADA,
            ZonedDateTime.now(ZoneOffset.UTC), LocalDate.now(ZoneOffset.UTC),
            new ArrayList<>(List.of("a", 1L)), new LinkedHashSet<>(Set.of("b")), new TreeMap<>(Map.of("k", "v")),
            List.of("immutable"), Collections.unmodifiableList(new ArrayList<>(List.of("unmodifiable"))),
            new String[]{"array"}, new int[]{1, 2}, TriState.YES);
        values.forEach(value -> assertDoesNotThrow(() -> roundTrip(mapper, value), () -> value.getClass().getName()));
    }

    @Test
    void verifyCasAndAdopterTypes() {
        val mapper = mapper();
        assertEquals("inner", ((Holder) roundTrip(mapper, new Holder().setValue("inner"))).getValue());
        assertInstanceOf(CustomUserSerializationTypes.ImplementsCasType.class,
            roundTrip(mapper, new CustomUserSerializationTypes.ImplementsCasType().setName("cas")));
        assertEquals("annotated", ((CustomUserSerializationTypes.Annotated)
            roundTrip(mapper, new CustomUserSerializationTypes.Annotated().setName("annotated"))).getName());
        assertEquals("listed", ((CustomUserSerializationTypes.Listed)
            roundTrip(mapper, new CustomUserSerializationTypes.Listed().setName("listed"))).getName());
        assertInstanceOf(IllegalStateException.class, roundTrip(mapper, new IllegalStateException("failure")));
    }

    @Test
    void verifyUnlistedTypesAreRefused() {
        val mapper = mapper();
        val unlisted = new CustomUserSerializationTypes.Unlisted().setName("unlisted");
        assertThrows(InvalidTypeIdException.class, () -> roundTrip(mapper, unlisted));
        assertThrows(InvalidTypeIdException.class, () -> roundTrip(mapper, new ArrayList<>(List.of(unlisted))));
        assertThrows(InvalidTypeIdException.class, () -> roundTrip(mapper, new CustomUserSerializationTypes.Unlisted[]{unlisted}));
        assertThrows(InvalidTypeIdException.class, () -> roundTrip(mapper, new BitSet()));
    }

    @Test
    void verifyTypesNamedInJson() {
        val mapper = mapper();
        val holder = Holder.class.getName();
        assertEquals(List.of("a"), mapper.readValue("{\"@class\":\"%s\",\"value\":[\"java.util.List\",[\"a\"]]}".formatted(holder), Holder.class).getValue());
        assertThrows(InvalidTypeIdException.class,
            () -> mapper.readValue("{\"@class\":\"%s\",\"value\":[\"java.util.BitSet\",[]]}".formatted(holder), Holder.class));
        assertThrows(InvalidTypeIdException.class,
            () -> mapper.readValue("{\"@class\":\"%s\",\"value\":{\"@class\":\"org.example.Missing\"}}".formatted(holder), Holder.class));
    }

    @Test
    void verifyListedPackage() {
        val validator = new CasPolymorphicTypeValidator(List.of("org.example.serialization."));
        assertEquals(CasPolymorphicTypeValidator.Validity.ALLOWED, validator.validateSubClassName(null,
            null, CustomUserSerializationTypes.Unlisted.class.getName()));
        assertEquals(CasPolymorphicTypeValidator.Validity.INDETERMINATE, new CasPolymorphicTypeValidator(List.of())
            .validateSubClassName(null, null, CustomUserSerializationTypes.Unlisted.class.getName()));
    }

    @Test
    void verifyListedJdkClasses() {
        val validator = new CasPolymorphicTypeValidator(List.of(BitSet.class.getName(), "java.net."));
        assertEquals(CasPolymorphicTypeValidator.Validity.ALLOWED, validator.validateSubClassName(null, null, BitSet.class.getName()));
        val type = TypeFactory.createDefaultInstance().constructType(Object.class);
        assertEquals(CasPolymorphicTypeValidator.Validity.DENIED, validator.validateSubClassName(null, type, "java.net.URL"));
        assertEquals(CasPolymorphicTypeValidator.Validity.DENIED,
            validator.validateSubClassName(null, type, "java.util.concurrent.TimeUnit"));
        assertEquals(CasPolymorphicTypeValidator.Validity.ALLOWED,
            validator.validateSubClassName(null, type, "org.springframework.util.LinkedCaseInsensitiveMap"));
    }

    enum TriState {
        YES, NO
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @Accessors(chain = true)
    static class Holder {
        private Object value;
    }
}

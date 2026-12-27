package org.apereo.cas.metadata;

import module java.base;
import org.apereo.cas.util.function.FunctionUtils;
import org.apereo.cas.util.serialization.JacksonObjectMapperFactory;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.boot.configurationmetadata.ConfigurationMetadataProperty;
import org.springframework.util.ReflectionUtils;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * This is {@link CasConfigurationMetadataCatalog}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@UtilityClass
public class CasConfigurationMetadataCatalog {

    private static final ObjectMapper MAPPER = JacksonObjectMapperFactory.builder()
        .defaultTypingEnabled(false).build().toObjectMapper();

    public static ObjectMapper getObjectMapper() {
        return MAPPER;
    }

    /**
     * Export.
     *
     * @param destination the destination
     * @param data        the data
     */
    public static void export(final File destination, final Object data) {
        FunctionUtils.doUnchecked(_ -> {
            val mapper = YAMLMapper.builder()
                .changeDefaultPropertyInclusion(handler -> handler.withValueInclusion(JsonInclude.Include.NON_DEFAULT)
                    .withContentInclusion(JsonInclude.Include.NON_DEFAULT))
                .configure(EnumFeature.WRITE_ENUMS_USING_TO_STRING, true)
                .configure(SerializationFeature.INDENT_OUTPUT, true)
                .configure(SerializationFeature.FAIL_ON_EMPTY_BEANS, false)
                .build();
            mapper.writeValue(destination, data);
        });
    }

    /**
     * Catalog cas properties container.
     *
     * @param query the query
     * @return the cas properties container
     */
    public static CasPropertiesContainer query(final ConfigurationMetadataCatalogQuery query) {
        return query(query, new CasConfigurationMetadataRepository());
    }

    /**
     * Query cas properties.
     *
     * @param query the query
     * @param repo  the repo
     * @return the cas properties container
     */
    public static CasPropertiesContainer query(final ConfigurationMetadataCatalogQuery query,
                                               final CasConfigurationMetadataRepository repo) {
        val allProperties = repo.getRepository()
            .getAllProperties()
            .entrySet()
            .stream()
            .filter(entry -> {
                if (query.getQueryType() == ConfigurationMetadataCatalogQuery.QueryTypes.CAS) {
                    return CasConfigurationMetadataRepository.isCasProperty(entry.getValue());
                }
                if (query.getQueryType() == ConfigurationMetadataCatalogQuery.QueryTypes.THIRD_PARTY) {
                    return !CasConfigurationMetadataRepository.isCasProperty(entry.getValue());
                }
                return true;
            })
            .filter(entry -> query.getQueryFilter().test(entry.getValue())).toList();

        val properties = allProperties
            .stream()
            .filter(entry -> doesPropertyBelongToModule(entry.getValue(), query, repo))
            .map(Map.Entry::getValue)
            .map(property -> collectReferenceProperty(property, repo))
            .filter(Objects::nonNull)
            .filter(property -> query.getRequiredPropertiesOnly() == null || query.getRequiredPropertiesOnly().equals(property.isRequired()))
            .sorted(Comparator.comparing(CasReferenceProperty::getName))
            .collect(Collectors.toCollection(TreeSet::new));
        return new CasPropertiesContainer(properties);
    }

    private static boolean doesPropertyBelongToModule(final ConfigurationMetadataProperty property,
                                                      final ConfigurationMetadataCatalogQuery query,
                                                      final CasConfigurationMetadataRepository repository) {
        return query.getModules().isEmpty() || repository.findSetting(property.getId())
            .filter(setting -> query.getModules().contains(setting.module()))
            .isPresent();
    }

    private static CasReferenceProperty collectReferenceProperty(final ConfigurationMetadataProperty property,
                                                                 final CasConfigurationMetadataRepository repository) {
        if (repository.getRepository().getAllGroups().containsKey(property.getId())) {
            return null;
        }

        val builder = CasReferenceProperty.builder();
        builder.owner(determinePropertySourceType(property));
        repository.findSetting(property.getId()).ifPresent(setting -> builder
            .owner(setting.owner())
            .module(setting.module())
            .required(setting.required())
            .duration(setting.duration())
            .expressionLanguage(setting.expressionLanguage())
            .regexPattern(setting.regularExpression()));
        builder.type(property.getType());
        val description = StringUtils.defaultString(
            StringUtils.defaultIfBlank(property.getDescription(), property.getShortDescription()));
        builder.description(description);
        builder.shortDescription(property.getShortDescription());
        builder.name(property.getId());
        builder.defaultValue(ObjectUtils.getIfNull(property.getDefaultValue(), StringUtils.EMPTY));
        if (property.isDeprecated()) {
            val deprecation = property.getDeprecation();
            builder.deprecationLevel(deprecation.getLevel().toString());
            if (deprecation.getShortReason() != null) {
                builder.deprecationReason(deprecation.getShortReason());
            }
            if (deprecation.getReplacement() != null) {
                builder.deprecationReplacement(deprecation.getReplacement());
            }
        }
        return builder.build();
    }

    private static String determinePropertySourceType(final ConfigurationMetadataProperty property) {
        return FunctionUtils.doUnchecked(() -> {
            val method = ReflectionUtils.findMethod(property.getClass(), "getSourceType");
            if (method == null) {
                return null;
            }
            method.setAccessible(true);
            return (String) method.invoke(property);
        });
    }

    /**
     * Container for properties.
     */
    public record CasPropertiesContainer(Set<CasReferenceProperty> properties) {
        /**
         * Determines whether this container has properties.
         *
         * @return true/false
         */
        public boolean hasProperties() {
            return properties != null && !properties.isEmpty();
        }
    }
}

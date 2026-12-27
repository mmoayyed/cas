package org.apereo.cas.metadata;

import module java.base;
import org.apereo.cas.configuration.model.support.ldap.LdapAuthenticationProperties;
import org.apereo.cas.metadata.rest.ConfigurationMetadataSearchResult;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link CasConfigurationMetadataRepositoryTests}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@Tag("CasConfiguration")
class CasConfigurationMetadataRepositoryTests {

    @Test
    void verifyOperation() {
        val repository = new CasConfigurationMetadataRepository();
        var properties = repository.getPropertiesWithType(LdapAuthenticationProperties.class);
        assertFalse(properties.isEmpty());
        properties = repository.getPropertiesWithType(Set.class);
        assertFalse(properties.isEmpty());
    }

    @Test
    void verifyRepositoryIsBuiltOnceOnFirstAccess() {
        val repository = new CasConfigurationMetadataRepository();
        val first = repository.getRepository();
        assertNotNull(first);
        assertSame(first, repository.getRepository());
    }

    @Test
    void verifyQueryOperation() throws Throwable {
        var properties = CasConfigurationMetadataCatalog.query(ConfigurationMetadataCatalogQuery
            .builder()
            .build());
        assertFalse(properties.properties().isEmpty());

        val file = Files.createTempFile("config", ".yml").toFile();
        CasConfigurationMetadataCatalog.export(file, properties);
        assertTrue(file.exists());

        properties = CasConfigurationMetadataCatalog.query(ConfigurationMetadataCatalogQuery
            .builder()
            .queryType(ConfigurationMetadataCatalogQuery.QueryTypes.CAS)
            .build());
        assertFalse(properties.properties().isEmpty());

        properties = CasConfigurationMetadataCatalog.query(ConfigurationMetadataCatalogQuery
            .builder()
            .modules(List.of("some-module-name"))
            .queryType(ConfigurationMetadataCatalogQuery.QueryTypes.THIRD_PARTY)
            .build());
        assertTrue(properties.properties().isEmpty());
    }

    @Test
    void verifyCasFactsAboutSettings() {
        val spring = """
            {
              "properties": [
                {"name": "cas.example.crypto.enabled", "type": "java.lang.Boolean", "description": "Enabled.",
                  "deprecated": true, "deprecation": {"level": "WARNING", "reason": "since 8.2.0"}},
                {"name": "example.other", "type": "java.lang.String", "sourceType": "org.example.Other"}
              ]
            }
            """;
        val cas = """
            {
              "groups": [],
              "properties": [
                {"name": "cas.example.crypto.enabled", "module": "cas-server-support-example",
                  "owner": "org.apereo.cas.ExampleProperties", "required": true, "duration": true}
              ]
            }
            """;
        val repository = new CasConfigurationMetadataRepository(List.of(spring.getBytes(StandardCharsets.UTF_8)),
            List.of(cas.getBytes(StandardCharsets.UTF_8)));
        assertTrue(repository.findSetting("example.other").isEmpty());

        val query = ConfigurationMetadataCatalogQuery.builder().modules(List.of("cas-server-support-example")).build();
        val properties = CasConfigurationMetadataCatalog.query(query, repository).properties();
        assertEquals(1, properties.size());
        val property = properties.iterator().next();
        assertEquals("cas.example.crypto.enabled", property.getName());
        assertEquals("org.apereo.cas.ExampleProperties", property.getOwner());
        assertTrue(property.isRequired());
        assertTrue(property.isDuration());
        assertFalse(property.isRegexPattern());
        assertEquals("WARNING", property.getDeprecationLevel());

        val result = new ConfigurationMetadataSearchResult(
            repository.getRepository().getAllProperties().get(property.getName()), repository);
        assertEquals("cas-server-support-example", result.getRequiredModule());
        assertFalse(result.isRequiredModuleAutomated());
        assertTrue(result.isRequiredProperty());
    }
}

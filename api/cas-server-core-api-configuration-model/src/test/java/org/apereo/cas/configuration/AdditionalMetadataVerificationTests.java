package org.apereo.cas.configuration;

import module java.base;
import org.apereo.cas.configuration.metadata.CasConfigurationMetadata;
import org.apereo.cas.configuration.metadata.ConfigurationMetadataGenerator;
import org.apereo.cas.test.CasTestExtension;
import org.apereo.cas.util.spring.boot.SpringBootTestAutoConfigurations;
import lombok.val;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.configurationmetadata.ConfigurationMetadataProperty;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.InvalidConfigurationPropertyNameException;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Test additional metadata validity.
 *
 * @since 6.0
 */
@SpringBootTestAutoConfigurations
@SpringBootTest(classes = AopAutoConfiguration.class)
@Tag("CasConfiguration")
@ExtendWith(CasTestExtension.class)
class AdditionalMetadataVerificationTests {

    @Autowired
    private ResourceLoader resourceLoader;

    private static Set<ConfigurationMetadataProperty> getProperties(final Resource jsonFile) throws IOException {
        val builder = JsonMapper.builderWithJackson2Defaults().findAndAddModules();
        builder.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        builder.configure(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS, true);
        val mapper = builder.build();
        val jsonNodeRoot = mapper.readTree(jsonFile.getInputStream());
        val propertiesNode = jsonNodeRoot.get("properties");
        val values = new TypeReference<Set<ConfigurationMetadataProperty>>() {
        };
        val reader = mapper.readerFor(values);
        return reader.readValue(propertiesNode);
    }

    /**
     * Make sure the property names are canonical (not camel case) otherwise app won't start.
     * Spring boot will prevent startup if property names aren't valid.
     * It may be that some replacement properties need array syntax but none should contain [0].
     *
     * @throws IOException if additional property file is missing
     */
    @Test
    void verifyMetaData() throws IOException {
        val resource = CasConfigurationProperties.class.getClassLoader().getResource("META-INF/additional-spring-configuration-metadata.json");
        assertNotNull(resource);
        val additionalMetadataJsonFile = resourceLoader.getResource(resource.toString());
        val additionalProps = getProperties(additionalMetadataJsonFile);
        for (val prop : additionalProps) {
            try {
                ConfigurationPropertyName.of(prop.getName());
            } catch (final InvalidConfigurationPropertyNameException e) {
                fail(e::getMessage);
            }
            val deprecation = prop.getDeprecation();
            if (deprecation != null && StringUtils.isNotBlank(deprecation.getReplacement())) {
                ConfigurationPropertyName.of(deprecation.getReplacement());
                if (deprecation.getReplacement().endsWith("[0]")) {
                    /* array references may work, but not at the end. */
                    fail("Deprecation replacement should not end in [0].");
                }
            }
        }
    }

    /**
     * The generator finds the sources of the module relative to its input, so the files go under the build directory
     * at the depth of the compiled metadata.
     */
    @Test
    void verifyGeneratedMetadata() throws Throwable {
        val directory = Files.createDirectories(Path.of("build", "tmp", UUID.randomUUID().toString(), "main", "META-INF"));
        val input = directory.resolve("input.json").toFile().getAbsoluteFile();
        val output = directory.resolve("output.json").toFile().getAbsoluteFile();
        try {
            Files.writeString(input.toPath(), """
                {
                  "groups": [
                    {"name": "cas", "type": "org.apereo.cas.configuration.CasConfigurationProperties"},
                    {"name": "cas.acceptable-usage-policy", "type": "org.apereo.cas.configuration.model.support.aup.AcceptableUsagePolicyProperties"},
                    {"name": "cas.authn", "type": "org.apereo.cas.configuration.model.core.authentication.AuthenticationProperties"},
                    {"name": "cas.authn.accept", "type": "org.apereo.cas.configuration.model.support.generic.AcceptAuthenticationProperties"},
                    {"name": "cas.authn.oidc", "type": "org.apereo.cas.configuration.model.support.oidc.OidcProperties"},
                    {"name": "cas.authn.oidc.response", "type": "org.apereo.cas.configuration.model.support.oidc.OidcResponseProperties"},
                    {"name": "cas.authn.oidc.response.crypto",
                      "type": "org.apereo.cas.configuration.model.core.util.EncryptionOptionalSigningOptionalJwkCryptographyProperties"},
                    {"name": "cas.ticket", "type": "org.apereo.cas.configuration.model.core.util.TicketProperties"},
                    {"name": "cas.ticket.crypto",
                      "type": "org.apereo.cas.configuration.model.core.util.EncryptionJwtSigningJwtCryptographyProperties"}
                  ],
                  "properties": [
                    {"name": "cas.acceptable-usage-policy.ldap",
                      "type": "java.util.List<org.apereo.cas.configuration.model.support.aup.LdapAcceptableUsagePolicyProperties>"},
                    {"name": "cas.authn.accept.state", "defaultValue": "active", "description": "The state.",
                      "type": "org.apereo.cas.configuration.model.core.authentication.AuthenticationHandlerStates",
                      "sourceType": "org.apereo.cas.configuration.model.support.generic.AcceptAuthenticationProperties"},
                    {"name": "cas.authn.accept.users", "type": "java.lang.String", "description": "Users. @deprecated since 1.0",
                      "deprecated": true, "deprecation": {}},
                    {"name": "cas.authn.oidc.response.crypto.enabled", "type": "java.lang.Boolean", "description": "Enabled."},
                    {"name": "cas.authn.wsfed", "type": "java.util.List<org.apereo.cas.configuration.model.support.wsfed.WsFederationDelegationProperties>"},
                    {"name": "cas.monitor.mongo", "type": "java.util.List<org.apereo.cas.configuration.model.core.monitor.MongoDbMonitorProperties>"},
                    {"name": "cas.ticket.crypto.enabled", "type": "java.lang.Boolean", "description": "Enabled."}
                  ],
                  "hints": []
                }
                """);
            ConfigurationMetadataGenerator.main(new String[]{input.getPath(), output.getPath()});

            val mapper = JsonMapper.builderWithJackson2Defaults().build();
            val metadata = mapper.readTree(output);
            val properties = metadata.get("properties").valueStream()
                .collect(Collectors.toMap(property -> property.get("name").asString(), Function.identity()));
            val state = properties.get("cas.authn.accept.state");
            assertFalse(state.has("deprecation"));
            assertFalse(state.has("sourceType"));
            val users = properties.get("cas.authn.accept.users");
            assertEquals("Users.", users.get("description").asString());
            assertEquals("WARNING", users.get("deprecation").get("level").asString());
            assertEquals("since 1.0", users.get("deprecation").get("reason").asString());
            assertTrue(properties.get("cas.ticket.crypto.enabled").has("deprecation"));
            assertTrue(properties.get("cas.authn.wsfed[].identity-attribute").has("deprecation"));
            assertTrue(properties.containsKey("cas.acceptable-usage-policy.ldap[].search-entry-handlers[].type"));
            assertTrue(properties.keySet().stream().noneMatch(name -> name.contains("search-entry-handlers.")));

            val hint = metadata.get("hints").valueStream()
                .filter(candidate -> "cas.authn.accept.state".equals(candidate.get("name").asString()))
                .findFirst()
                .orElseThrow();
            assertEquals(List.of("ACTIVE", "STANDBY"), hint.get("values").valueStream().map(value -> value.get("value").asString()).toList());
            assertTrue(metadata.get("groups").valueStream()
                .filter(group -> "cas.authn.oidc.response.crypto".equals(group.get("name").asString()))
                .allMatch(group -> group.hasNonNull("description")));

            val casMetadata = mapper.readValue(directory.resolve(CasConfigurationMetadata.FILE_NAME), CasConfigurationMetadata.class);
            val settings = casMetadata.properties()
                .stream()
                .collect(Collectors.toMap(CasConfigurationMetadata.Setting::name, Function.identity()));
            val crypto = settings.get("cas.authn.oidc.response.crypto.enabled");
            assertEquals("cas-server-support-oidc", crypto.module());
            assertFalse(crypto.automated());
            assertEquals("org.apereo.cas.configuration.model.core.util.EncryptionOptionalSigningOptionalJwkCryptographyProperties", crypto.owner());
            assertFalse(crypto.required());
            assertTrue(settings.get("cas.authn.accept.users").required());
            assertEquals("cas-server-support-aup-ldap", settings.get("cas.acceptable-usage-policy.ldap[].validator.type").module());
            assertEquals("cas-server-support-mongo-monitor", settings.get("cas.monitor.mongo[].host").module());
            assertEquals("cas-server-support-aup-ldap",
                settings.get("cas.acceptable-usage-policy.ldap[].search-entry-handlers[].case-change.attribute-names").module());
            assertTrue(casMetadata.groups()
                .stream()
                .anyMatch(group -> "cas.authn.oidc.response.crypto".equals(group.name()) && "cas-server-core-util".equals(group.module())));
        } finally {
            FileUtils.deleteDirectory(directory.getParent().getParent().toFile());
        }
    }
}

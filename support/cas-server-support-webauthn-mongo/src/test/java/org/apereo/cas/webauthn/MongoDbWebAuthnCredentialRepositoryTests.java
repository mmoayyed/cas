package org.apereo.cas.webauthn;

import module java.base;
import org.apereo.cas.config.CasMongoDbWebAuthnAutoConfiguration;
import org.apereo.cas.util.junit.EnabledIfListeningOnPort;
import org.apereo.cas.webauthn.storage.BaseWebAuthnCredentialRepositoryTests;
import lombok.Getter;
import lombok.val;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.context.TestPropertySource;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link MongoDbWebAuthnCredentialRepositoryTests}.
 *
 * @author Misagh Moayyed
 * @since 6.3.0
 */
@TestPropertySource(
    properties = {
        "cas.authn.mfa.web-authn.mongo.host=localhost",
        "cas.authn.mfa.web-authn.mongo.port=27017",
        "cas.authn.mfa.web-authn.mongo.drop-collection=true",
        "cas.authn.mfa.web-authn.mongo.user-id=root",
        "cas.authn.mfa.web-authn.mongo.password=secret",
        "cas.authn.mfa.web-authn.mongo.database-name=mfa",
        "cas.authn.mfa.web-authn.mongo.authentication-database-name=admin"
    })
@Tag("MongoDbMFA")
@Getter
@EnabledIfListeningOnPort(port = 27017)
@ImportAutoConfiguration(CasMongoDbWebAuthnAutoConfiguration.class)
class MongoDbWebAuthnCredentialRepositoryTests extends BaseWebAuthnCredentialRepositoryTests {
    @Autowired
    @Qualifier("mongoWebAuthnTemplate")
    private MongoOperations mongoTemplate;

    @BeforeEach
    void cleanUp() {
        val query = new Query();
        query.addCriteria(Criteria.where(MongoDbWebAuthnCredentialRegistration.FIELD_USERNAME).exists(true));
        val collection = casProperties.getAuthn().getMfa().getWebAuthn().getMongo().getCollection();
        this.mongoTemplate.remove(query, MongoDbWebAuthnCredentialRegistration.class, collection);
    }

    /**
     * Storage is set up, and dropped first when configured to, once per application context by a singleton that the
     * refresh-scoped beans depend on, so rebuilding them on a configuration refresh drops nothing.
     *
     * @param applicationContext the application context
     */
    @Test
    void verifyStorageSetUpOncePerContext(final ConfigurableApplicationContext applicationContext) {
        val beanFactory = applicationContext.getBeanFactory();
        assertTrue(beanFactory.getBeanDefinition("mongoWebAuthnInitializer").isSingleton());
        assertTrue(List.of(Objects.requireNonNull(beanFactory.getBeanDefinition("webAuthnCredentialRepository").getDependsOn()))
            .contains("mongoWebAuthnInitializer"));
    }
}

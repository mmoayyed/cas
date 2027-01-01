package org.apereo.cas.oidc.web.response;

import module java.base;
import org.apereo.cas.oidc.AbstractOidcTests;
import org.apereo.cas.oidc.issuer.OidcIssuerService;
import org.apereo.cas.util.crypto.CipherExecutor;
import com.github.benmanes.caffeine.cache.LoadingCache;
import lombok.val;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cloud.autoconfigure.RefreshAutoConfiguration;
import org.springframework.test.context.TestPropertySource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link OidcJwtResponseModeCipherExecutorTests}.
 *
 * @author Misagh Moayyed
 * @since 6.4.0
 */
@Tag("OIDC")
class OidcJwtResponseModeCipherExecutorTests extends AbstractOidcTests {

    /**
     * A strategy that is not known is reported rather than leave tokens and responses without signing and encryption.
     */
    @ParameterizedTest
    @CsvSource({
        "cas.authn.oauth.access-token.crypto.strategy-type,OidcCryptoConfiguration,oidcAccessTokenJwtCipherExecutor",
        "cas.authn.oidc.response.crypto.strategy-type,OidcResponseModesConfiguration,oidcResponseModeJwtCipherExecutor"
    })
    void verifyUnknownStrategyIsReported(final String property, final String configuration, final String beanName) throws Throwable {
        new ApplicationContextRunner()
            .withInitializer(context -> context.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor()))
            .withConfiguration(AutoConfigurations.of(RefreshAutoConfiguration.class))
            .withUserConfiguration(Class.forName("org.apereo.cas.config.OidcConfiguration$" + configuration))
            .withBean(OidcIssuerService.BEAN_NAME, OidcIssuerService.class, () -> mock(OidcIssuerService.class))
            .withBean("oidcDefaultJsonWebKeystoreCache", LoadingCache.class, () -> mock(LoadingCache.class))
            .withPropertyValues(property + "=SIGN_ENCRYPT")
            .run(context -> {
                val exception = assertThrows(BeanCreationException.class,
                    () -> context.getBean(beanName, CipherExecutor.class).isEnabled());
                assertInstanceOf(IllegalArgumentException.class, exception.getRootCause());
            });
    }

    @TestPropertySource(properties = {
        "cas.authn.oidc.response.crypto.signing-enabled=false",
        "cas.authn.oidc.response.crypto.encryption-enabled=true",
        "cas.authn.oidc.response.crypto.strategy-type=SIGN_AND_ENCRYPT"
    })
    @Nested
    class EncryptOnlyTests extends AbstractOidcTests {
        @Test
        void verifyOperation() throws Throwable {
            val at = getAccessToken();
            val encoded = oidcResponseModeJwtCipherExecutor.encode(at.getId());
            assertNotNull(encoded);
            val decoded = oidcResponseModeJwtCipherExecutor.decode(encoded);
            assertNotNull(decoded);
            assertEquals(at.getId(), decoded);
        }
    }

    @TestPropertySource(properties = {
        "cas.authn.oidc.response.crypto.signing-enabled=true",
        "cas.authn.oidc.response.crypto.encryption-enabled=false",
        "cas.authn.oidc.response.crypto.strategy-type=SIGN_AND_ENCRYPT"
    })
    @Nested
    class SignOnlyTests extends AbstractOidcTests {
        @Test
        void verifyOperation() throws Throwable {
            val at = getAccessToken();
            val encoded = oidcResponseModeJwtCipherExecutor.encode(at.getId());
            assertNotNull(encoded);
            val decoded = oidcResponseModeJwtCipherExecutor.decode(encoded);
            assertNotNull(decoded);
            assertEquals(at.getId(), decoded);
        }
    }

    @TestPropertySource(properties = {
        "cas.authn.oidc.response.crypto.signing-enabled=true",
        "cas.authn.oidc.response.crypto.encryption-enabled=true",
        "cas.authn.oidc.response.crypto.strategy-type=SIGN_AND_ENCRYPT"
    })
    @Nested
    class SignAndEncryptTests extends AbstractOidcTests {
        @Test
        void verifyOperation() throws Throwable {
            val at = getAccessToken();
            val encoded = oidcResponseModeJwtCipherExecutor.encode(at.getId());
            assertNotNull(encoded);
            val decoded = oidcResponseModeJwtCipherExecutor.decode(encoded);
            assertNotNull(decoded);
            assertEquals(at.getId(), decoded);
        }
    }
}

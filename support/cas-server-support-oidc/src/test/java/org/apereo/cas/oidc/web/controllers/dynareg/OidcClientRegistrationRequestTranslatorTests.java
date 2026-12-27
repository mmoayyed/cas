package org.apereo.cas.oidc.web.controllers.dynareg;

import module java.base;
import org.apereo.cas.oidc.AbstractOidcTests;
import org.apereo.cas.oidc.OidcConstants;
import org.apereo.cas.oidc.dynareg.OidcClientRegistrationRequest;
import org.apereo.cas.support.oauth.OAuth20Constants;
import lombok.val;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.test.context.TestPropertySource;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link OidcClientRegistrationRequestTranslatorTests}.
 *
 * @author Misagh Moayyed
 * @since 6.6.0
 */
@Tag("OIDC")
class OidcClientRegistrationRequestTranslatorTests {

    @Nested
    @TestPropertySource(properties = {
        "cas.authn.oidc.registration.dynamic-client-registration-mode=OPEN",
        "cas.authn.oidc.vc.issuer.credential-configurations.myorg.scope=myorg_credential"
    })
    class OpenRegistrationMode extends AbstractOidcTests {

        @Autowired
        @Qualifier("oidcClientRegistrationRequestTranslator")
        private OidcClientRegistrationRequestTranslator oidcClientRegistrationRequestTranslator;

        @Test
        void verifyBadLogo() {
            val registrationRequest = new OidcClientRegistrationRequest();
            registrationRequest.setRedirectUris(List.of("https://apereo.github.io"));
            registrationRequest.setLogo("https://github.com/apereo.can");
            assertThrows(IllegalArgumentException.class,
                () -> oidcClientRegistrationRequestTranslator.translate(registrationRequest, Optional.empty()));
        }

        @Test
        void verifyBadPolicy() {
            val registrationRequest = new OidcClientRegistrationRequest();
            registrationRequest.setRedirectUris(List.of("https://apereo.github.io"));
            registrationRequest.setPolicyUri("https://github.com/apereo.can");
            assertThrows(IllegalArgumentException.class,
                () -> oidcClientRegistrationRequestTranslator.translate(registrationRequest, Optional.empty()));
        }

        /**
         * The policy and terms of service URIs are links on the consent page, so only web URLs are accepted, whatever host
         * they name; post logout redirect URIs may use any scheme, private-use ones included, but one that runs script or reads
         * local resources, however it is written.
         *
         * @throws Throwable the throwable
         */
        @Test
        void verifyLinksMustBeWebUrls() throws Throwable {
            for (val uri : List.of("javascript://apereo.github.io/%0Aalert(1)", "data:text/html,<p>", "apereo.github.io/tos")) {
                val termsOfUse = new OidcClientRegistrationRequest();
                termsOfUse.setRedirectUris(List.of("https://apereo.github.io"));
                termsOfUse.setTermsOfUseUri(uri);
                assertThrows(IllegalArgumentException.class,
                    () -> oidcClientRegistrationRequestTranslator.translate(termsOfUse, Optional.empty()), uri);
                val policy = new OidcClientRegistrationRequest();
                policy.setRedirectUris(List.of("https://apereo.github.io"));
                policy.setPolicyUri(uri);
                assertThrows(IllegalArgumentException.class,
                    () -> oidcClientRegistrationRequestTranslator.translate(policy, Optional.empty()), uri);
            }
            val postLogout = new OidcClientRegistrationRequest();
            postLogout.setRedirectUris(List.of("https://apereo.github.io"));
            for (val logoutUri : List.of("javascript:alert(1)", "https://apereo.github.io/bye,javascript:alert(1)", " JavaScript:alert(1)",
                "java\tscript:alert(1)", "\u0000javascript:alert(1)", "javascript\u200b:alert(1)", "vbscript:msgbox(1)",
                "blob:https://apereo.github.io/6b8b", "file:///etc/passwd", "about:blank", "//apereo.github.io/bye", "apereo.github.io/bye")) {
                postLogout.setPostLogoutRedirectUris(List.of("https://apereo.github.io/bye", logoutUri));
                assertThrows(IllegalArgumentException.class,
                    () -> oidcClientRegistrationRequestTranslator.translate(postLogout, Optional.empty()), logoutUri);
            }

            val registrationRequest = new OidcClientRegistrationRequest();
            registrationRequest.setRedirectUris(List.of("https://apereo.github.io"));
            registrationRequest.setPostLogoutRedirectUris(List.of("https://apereo.github.io/#/bye", "com.example.app:/logout", "myapp://callback"));
            registrationRequest.setTermsOfUseUri("https://apereo.github.io/tos");
            registrationRequest.setPolicyUri("https://apereo.github.io/policy");
            val registeredService = oidcClientRegistrationRequestTranslator.translate(registrationRequest, Optional.empty());
            assertEquals("https://apereo.github.io/tos", registeredService.getPrivacyUrl());
            assertEquals("https://apereo.github.io/policy", registeredService.getInformationUrl());
        }

        @Test
        void verifyUmaScopesOnlyWhenRequested() throws Throwable {
            val umaScopes = Set.of(OAuth20Constants.UMA_PROTECTION_SCOPE, OAuth20Constants.UMA_AUTHORIZATION_SCOPE);
            assertTrue(casProperties.getAuthn().getOidc().getDiscovery().getScopes().containsAll(umaScopes));

            val registrationRequest = new OidcClientRegistrationRequest();
            registrationRequest.setRedirectUris(List.of("https://apereo.github.io/uma"));
            val unscoped = oidcClientRegistrationRequestTranslator.translate(registrationRequest, Optional.empty());
            assertTrue(unscoped.getScopes().contains(OidcConstants.StandardScopes.OPENID.getScope()));
            assertTrue(unscoped.getScopes().contains(OidcConstants.StandardScopes.PROFILE.getScope()));
            assertTrue(unscoped.getScopes().stream().noneMatch(umaScopes::contains));
            assertFalse(unscoped.getScopes().contains("myorg_credential"));

            registrationRequest.setScope("openid uma_protection");
            val scoped = oidcClientRegistrationRequestTranslator.translate(registrationRequest, Optional.empty());
            assertEquals(Set.of(OidcConstants.StandardScopes.OPENID.getScope(), OAuth20Constants.UMA_PROTECTION_SCOPE), scoped.getScopes());

            registrationRequest.setScope("openid myorg_credential");
            val credential = oidcClientRegistrationRequestTranslator.translate(registrationRequest, Optional.empty());
            assertEquals(Set.of(OidcConstants.StandardScopes.OPENID.getScope(), "myorg_credential"), credential.getScopes());
        }
    }
}

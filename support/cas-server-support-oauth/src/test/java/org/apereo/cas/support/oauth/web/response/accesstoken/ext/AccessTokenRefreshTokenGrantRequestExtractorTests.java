package org.apereo.cas.support.oauth.web.response.accesstoken.ext;

import module java.base;
import org.apereo.cas.AbstractOAuth20Tests;
import org.apereo.cas.OAuth20TestUtils;
import org.apereo.cas.services.UnauthorizedServiceException;
import org.apereo.cas.support.oauth.OAuth20Constants;
import org.apereo.cas.support.oauth.OAuth20GrantTypes;
import org.apereo.cas.support.oauth.OAuth20ResponseTypes;
import org.apereo.cas.ticket.OAuth20UnauthorizedScopeRequestException;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * This is {@link AccessTokenRefreshTokenGrantRequestExtractorTests}.
 *
 * @author Misagh Moayyed
 * @since 6.4.0
 */
@Tag("OAuth")
class AccessTokenRefreshTokenGrantRequestExtractorTests extends AbstractOAuth20Tests {
    @Autowired
    @Qualifier("accessTokenRefreshTokenGrantRequestExtractor")
    private AccessTokenGrantRequestExtractor extractor;

    @Test
    void verifyNoService() {
        val request = new MockHttpServletRequest();
        val service = getRegisteredService(UUID.randomUUID().toString(), UUID.randomUUID().toString(), CLIENT_SECRET);
        request.addParameter(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.REFRESH_TOKEN.getType());
        request.addParameter(OAuth20Constants.CLIENT_ID, service.getClientId());

        val response = new MockHttpServletResponse();
        assertEquals(OAuth20ResponseTypes.NONE, extractor.getResponseType());

        assertTrue(extractor.supports(request));

        assertThrows(UnauthorizedServiceException.class, () -> extractor.extract(request, response));
    }

    @Test
    void verifyDeviceSecretExtraction() throws Throwable {
        val service = getRegisteredService(UUID.randomUUID().toString(), UUID.randomUUID().toString(), CLIENT_SECRET);
        servicesManager.save(service);

        val refreshToken = OAuth20TestUtils.getRefreshToken(service.getServiceId(), service.getClientId());
        when(refreshToken.getScopes()).thenReturn(Set.of("openid"));
        ticketRegistry.addTicket(refreshToken);

        val request = new MockHttpServletRequest();
        request.addParameter(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.REFRESH_TOKEN.getType());
        request.addParameter(OAuth20Constants.CLIENT_ID, service.getClientId());
        request.addParameter(OAuth20Constants.CLIENT_SECRET, CLIENT_SECRET);
        request.addParameter(OAuth20Constants.REFRESH_TOKEN, refreshToken.getId());
        val response = new MockHttpServletResponse();
        assertNull(extractor.extract(request, response).getDeviceSecret());

        request.addParameter(OAuth20Constants.DEVICE_SECRET, "device-secret");
        assertEquals("device-secret", extractor.extract(request, response).getDeviceSecret());
    }

    /**
     * Refresh tokens of a public client rotate even when the client is not set to renew them (OAuth 2.1, section 4.3.1);
     * a confidential client keeps its setting.
     */
    @Test
    void verifyPublicClientRefreshTokensRotate() throws Throwable {
        val publicClient = getRegisteredService(UUID.randomUUID().toString(), UUID.randomUUID().toString(), CLIENT_SECRET);
        publicClient.setClientSecrets(new ArrayList<>());
        publicClient.setGenerateRefreshToken(true);
        publicClient.setRenewRefreshToken(false);
        servicesManager.save(publicClient);
        val publicRequest = newRefreshTokenRequest(publicClient.getServiceId(), publicClient.getClientId());
        val rotated = extractor.extract(publicRequest, new MockHttpServletResponse());
        assertTrue(rotated.isGenerateRefreshToken());
        assertTrue(rotated.isExpireOldRefreshToken());

        val confidentialClient = getRegisteredService(UUID.randomUUID().toString(), UUID.randomUUID().toString(), CLIENT_SECRET);
        confidentialClient.setGenerateRefreshToken(true);
        confidentialClient.setRenewRefreshToken(false);
        servicesManager.save(confidentialClient);
        val confidentialRequest = newRefreshTokenRequest(confidentialClient.getServiceId(), confidentialClient.getClientId());
        confidentialRequest.addParameter(OAuth20Constants.CLIENT_SECRET, CLIENT_SECRET);
        val kept = extractor.extract(confidentialRequest, new MockHttpServletResponse());
        assertFalse(kept.isGenerateRefreshToken());
        assertFalse(kept.isExpireOldRefreshToken());
    }

    private MockHttpServletRequest newRefreshTokenRequest(final String serviceId, final String clientId) throws Throwable {
        val refreshToken = OAuth20TestUtils.getRefreshToken(serviceId, clientId);
        when(refreshToken.getScopes()).thenReturn(Set.of("openid"));
        ticketRegistry.addTicket(refreshToken);
        val request = new MockHttpServletRequest();
        request.addParameter(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.REFRESH_TOKEN.getType());
        request.addParameter(OAuth20Constants.CLIENT_ID, clientId);
        request.addParameter(OAuth20Constants.REFRESH_TOKEN, refreshToken.getId());
        return request;
    }

    @Test
    void verifyScopeExtraction() throws Throwable {
        val service = getRegisteredService(UUID.randomUUID().toString(), UUID.randomUUID().toString(), CLIENT_SECRET);
        service.setScopes(Set.of("openid", "email", "profile"));
        servicesManager.save(service);

        val refreshToken = OAuth20TestUtils.getRefreshToken(service.getServiceId(), service.getClientId());
        when(refreshToken.getScopes()).thenReturn(Set.of("openid", "email"));
        when(refreshToken.getId()).thenReturn("RT-1");
        ticketRegistry.addTicket(refreshToken);

        val request = new MockHttpServletRequest();
        request.addParameter(OAuth20Constants.GRANT_TYPE, OAuth20GrantTypes.REFRESH_TOKEN.getType());
        request.addParameter(OAuth20Constants.CLIENT_ID, service.getClientId());
        request.addParameter(OAuth20Constants.CLIENT_SECRET, CLIENT_SECRET);
        request.addParameter(OAuth20Constants.REFRESH_TOKEN, "RT-1");

        request.addParameter(OAuth20Constants.SCOPE, "email");
        val response = new MockHttpServletResponse();
        
        var result = extractor.extract(request, response);
        assertEquals(Set.of("email"), result.getScopes());

        request.setParameter(OAuth20Constants.SCOPE, StringUtils.EMPTY);
        result = extractor.extract(request, response);
        assertEquals(Set.of("openid", "email"), result.getScopes());

        request.setParameter(OAuth20Constants.SCOPE, "openid email");
        result = extractor.extract(request, response);
        assertEquals(Set.of("openid", "email"), result.getScopes());

        request.setParameter(OAuth20Constants.SCOPE, "email profile");
        assertThrows(OAuth20UnauthorizedScopeRequestException.class,
            () -> extractor.extract(request, response));
    }
}

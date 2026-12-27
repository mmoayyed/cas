package org.apereo.cas.web;

import module java.base;
import org.apereo.cas.authentication.Credential;
import org.apereo.cas.authentication.credential.BasicIdentifiableCredential;
import org.apereo.cas.authentication.metadata.BasicCredentialMetadata;
import org.apereo.cas.services.RegisteredServiceTestUtils;
import org.apereo.cas.token.authentication.TokenCredential;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link TokenCredentialTests}.
 *
 * @author Misagh Moayyed
 * @since 6.1.0
 */
@Tag("Authentication")
class TokenCredentialTests {
    @Test
    void verifyTokenFromParameter() {
        val credential = new TokenCredential("tokenid", RegisteredServiceTestUtils.getService());
        val metadata = new BasicCredentialMetadata(credential);
        assertNotNull(metadata.getCredentialClass());
    }

    @Test
    void verifyTokenIsNeverTheIdentifier() {
        val token = UUID.randomUUID().toString();
        val credential = new TokenCredential(token, RegisteredServiceTestUtils.getService());
        assertEquals(token, credential.getToken());
        assertEquals(token, TokenCredential.tokenOf(credential));
        assertEquals(Credential.UNKNOWN_ID, credential.getId());
        assertEquals(Credential.UNKNOWN_ID, credential.getCredentialMetadata().getId());
        assertFalse(credential.toString().contains(token));
        assertEquals(token, TokenCredential.tokenOf(new BasicIdentifiableCredential(token)));
        credential.clearSecrets();
        assertTrue(credential.getToken().isEmpty());
    }
}

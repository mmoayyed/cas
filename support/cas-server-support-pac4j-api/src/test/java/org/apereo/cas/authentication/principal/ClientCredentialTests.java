package org.apereo.cas.authentication.principal;

import module java.base;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.pac4j.core.credentials.TokenCredentials;
import org.pac4j.core.profile.CommonProfile;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link ClientCredentialTests}.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Tag("Delegation")
class ClientCredentialTests {

    @Test
    void verifyToStringWithoutCredentialsOrProfile() {
        val credential = new ClientCredential();
        assertEquals("ClientCredential(clientName=null)", assertDoesNotThrow(credential::toString));
    }

    @Test
    void verifyToStringIsStableBeforeAuthentication() {
        val credential = new ClientCredential(new TokenCredentials("idp-bearer-token"), "client");
        val text = credential.toString();
        assertEquals("ClientCredential(clientName=client)", text);
        assertEquals(text, credential.toString());
        assertFalse(text.contains("idp-bearer-token"));
        assertFalse(text.contains(ClientCredential.NOT_YET_AUTHENTICATED));
    }

    @Test
    void verifyToStringNamesProfileOnly() {
        val profile = new CommonProfile();
        profile.setId("casuser");
        profile.addAttribute("access_token", "idp-access-token");
        val credentials = new TokenCredentials("idp-bearer-token");
        credentials.setUserProfile(profile);
        val credential = new ClientCredential(credentials, "client");
        val text = credential.toString();
        assertEquals("ClientCredential(clientName=client, profileId=" + profile.getTypedId() + ')', text);
        assertFalse(text.contains("idp-access-token"));
        assertFalse(text.contains("idp-bearer-token"));
        credential.setTypedIdUsed(false);
        assertEquals("ClientCredential(clientName=client, profileId=casuser)", credential.toString());
    }
}

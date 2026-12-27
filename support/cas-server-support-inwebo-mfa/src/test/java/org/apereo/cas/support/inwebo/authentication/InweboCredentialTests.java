package org.apereo.cas.support.inwebo.authentication;

import module java.base;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link InweboCredentialTests}.
 *
 * @author Misagh Moayyed
 * @since 6.4.0
 */
@Tag("MFAProvider")
class InweboCredentialTests {

    @Test
    void verifyOperation() {
        val results = new InweboCredential("user");
        results.setAlreadyAuthenticated(true);
        results.setDeviceName("DeviceName");
        results.setOtp("987654");
        assertTrue(results.toString().contains("DeviceName"));
        assertFalse(results.toString().contains("987654"));
        results.clearSecrets();
        assertTrue(results.getOtp().isEmpty());
        assertNotNull(results.getLogin());
    }
}

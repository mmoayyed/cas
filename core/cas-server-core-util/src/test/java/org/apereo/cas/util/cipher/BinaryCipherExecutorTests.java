package org.apereo.cas.util.cipher;

import module java.base;
import org.apereo.cas.util.crypto.DecryptionException;
import lombok.val;
import org.apache.commons.lang3.ArrayUtils;
import org.jooq.lambda.UncheckedException;
import org.jose4j.lang.JoseException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.apereo.cas.util.junit.Assertions.assertThrowsWithRootCause;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Test cases for {@link BaseBinaryCipherExecutor}.
 *
 * @author Misagh Moayyed
 * @since 4.2
 */
@Tag("Cipher")
class BinaryCipherExecutorTests {
    private static final String TEST_VALUE = "ThisIsATestValueThatIsGoingToBeEncodedAndDecodedAgainAndAgain";

    @Test
    void checkEncodingDecoding() {
        val cipher = new TestBinaryCipherExecutor("MTIzNDU2Nzg5MDEyMzQ1Ng==",
            "szxK-5_eJjs-aUj-64MpUZ-GPPzGLhYPLGl0wrYjYNVAGva2P0lLe6UGKGM7k8dWxsOVGutZWgvmY3l5oVPO3w",
            512,
            16);
        val bytes = cipher.encode(TEST_VALUE.getBytes(StandardCharsets.UTF_8), ArrayUtils.EMPTY_OBJECT_ARRAY);
        val decoded = cipher.decode(bytes, ArrayUtils.EMPTY_OBJECT_ARRAY);
        assertEquals(TEST_VALUE, new String(decoded, StandardCharsets.UTF_8));
    }

    @Test
    void checkEncodingDecodingBadKeys() {
        val cipher = new TestBinaryCipherExecutor("0000", "1234", 512, 16) {
        };
        assertThrowsWithRootCause(DecryptionException.class, JoseException.class,
            () -> cipher.decode(TEST_VALUE.getBytes(StandardCharsets.UTF_8)));
        assertThrowsWithRootCause(UncheckedException.class, InvalidKeyException.class,
            () -> cipher.encode(TEST_VALUE.getBytes(StandardCharsets.UTF_8), ArrayUtils.EMPTY_OBJECT_ARRAY));
    }

    @Test
    void checkDecoderWithRootCause() {
        val cipher = new TestBinaryCipherExecutor("0000", "1234", 512, 16) {
        };
        assertThrowsWithRootCause(DecryptionException.class, JoseException.class,
            () -> cipher.decode(TEST_VALUE.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void checkLegacyKeys() {
        val cipher = new TestBinaryCipherExecutor("1234567890123456",
            "szxK-5_eJjs-aUj-64MpUZ-GPPzGLhYPLGl0wrYjYNVAGva2P0lLe6UGKGM7k8dWxsOVGutZWgvmY3l5oVPO3w",
            512,
            16);
        val bytes = cipher.encode(TEST_VALUE.getBytes(StandardCharsets.UTF_8), ArrayUtils.EMPTY_OBJECT_ARRAY);
        val decoded = cipher.decode(bytes, ArrayUtils.EMPTY_OBJECT_ARRAY);
        assertEquals(TEST_VALUE, new String(decoded, StandardCharsets.UTF_8));
    }

    @Test
    void verifySigningKeyLocationWithoutPrivateKeyIsRefused() {
        val exception = assertThrows(CompletionException.class,
            () -> new TestBinaryCipherExecutor("MTIzNDU2Nzg5MDEyMzQ1Ng==", "classpath:keys/RSA2048Public.key", 512, 16));
        assertInstanceOf(IllegalArgumentException.class, exception.getCause());
    }

    @ParameterizedTest
    @CsvSource({
        "file:///etc/cas/flow.key, 16",
        "classpath:keys/RSA2048Public.key, 256"
    })
    void verifyLocationAsEncryptionKeyIsRefused(final String location, final int encryptionKeySize) {
        val exception = assertThrows(CompletionException.class,
            () -> new TestBinaryCipherExecutor(location, null, 512, encryptionKeySize));
        assertInstanceOf(IllegalArgumentException.class, exception.getCause());
    }

    private static class TestBinaryCipherExecutor extends BaseBinaryCipherExecutor {
        TestBinaryCipherExecutor(final String encKey, final String signingKey, final int sKey, final int eKey) {
            super(encKey, signingKey, sKey, eKey, "Test");
        }
    }
}

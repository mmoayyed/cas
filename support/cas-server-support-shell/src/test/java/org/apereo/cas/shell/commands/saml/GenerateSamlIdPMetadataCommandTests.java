package org.apereo.cas.shell.commands.saml;

import module java.base;
import org.apereo.cas.shell.commands.BaseCasShellCommandTests;
import lombok.val;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link GenerateSamlIdPMetadataCommandTests}.
 *
 * @author Misagh Moayyed
 * @since 6.2.0
 */
@Tag("SHELL")
class GenerateSamlIdPMetadataCommandTests extends BaseCasShellCommandTests {
    @Test
    void verifyOperation(@TempDir final Path directory) throws Exception {
        generate(directory, "https://one.example.org", "--subjectAltNames=helloworld");
        assertTrue(readMetadata(directory).contains("https://one.example.org"));
        val credentials = readCredentials(directory);
        assertEquals(4, credentials.size());

        generate(directory, "https://two.example.org");
        assertTrue(readMetadata(directory).contains("https://one.example.org"));

        generate(directory, "https://two.example.org", "--force=true");
        assertTrue(readMetadata(directory).contains("https://two.example.org"));
        assertFalse(readMetadata(directory).contains("https://one.example.org"));
        assertTrue(Files.readString(directory.resolve("idp-metadata.xml.bak")).contains("https://one.example.org"));
        assertEquals(credentials, readCredentials(directory));
    }

    @Test
    void verifyForcedInEmptyDirectory(@TempDir final Path directory) throws Exception {
        generate(directory, "https://one.example.org", "--force=true");
        assertTrue(readMetadata(directory).contains("https://one.example.org"));
        assertEquals(4, readCredentials(directory).size());
    }

    private void generate(final Path directory, final String entityId, final String... options) throws Exception {
        runShellCommand(() -> "generate-idp-metadata --metadataLocation=%s --entityId=%s %s"
            .formatted(directory, entityId, String.join(" ", options)).trim());
    }

    private static String readMetadata(final Path directory) throws IOException {
        return Files.readString(directory.resolve("idp-metadata.xml"));
    }

    private static Map<String, String> readCredentials(final Path directory) throws IOException {
        val credentials = new TreeMap<String, String>();
        try (val files = Files.newDirectoryStream(directory, "*.{crt,key}")) {
            for (val file : files) {
                credentials.put(file.getFileName().toString(), Files.readString(file));
            }
        }
        return credentials;
    }
}

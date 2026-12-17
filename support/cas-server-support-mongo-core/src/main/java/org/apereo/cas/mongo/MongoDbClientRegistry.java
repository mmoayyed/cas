package org.apereo.cas.mongo;

import module java.base;
import org.apereo.cas.configuration.model.support.mongo.BaseMongoDbProperties;
import org.apereo.cas.util.RegexUtils;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.event.ClusterClosedEvent;
import com.mongodb.event.ClusterListener;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;

/**
 * The MongoDB clients CAS creates, each with the feature it was made for, such as the ticket registry or consent.
 * Clients are held weakly, so one that is discarded, such as on a refresh, goes with it, and a client is dropped once it
 * is closed: its cluster reports the closing to a listener added to the client's settings. The driver delivers that report
 * on its own thread, so a client may still be listed for a moment after it is closed.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@UtilityClass
public class MongoDbClientRegistry {
    private static final Pattern WORD_BOUNDARY = RegexUtils.createPattern("(?<=[a-z0-9])(?=[A-Z])", 0);

    private static final Map<String, String> LABELS = Map.of(
        "MongoDbMonitorProperties", "Health Monitor",
        "MongoDbOidcJsonWebKeystoreProperties", "OIDC Keystore",
        "MongoDbSamlMetadataProperties", "SAML2 Metadata",
        "Pac4jSamlServiceProviderMetadataMongoDbProperties", "Delegated SAML2 Metadata",
        "WebAuthnMongoDbMultifactorProperties", "WebAuthn Multifactor",
        "YubiKeyMongoDbMultifactorProperties", "YubiKey Multifactor");

    private static final Queue<Registration> REGISTRATIONS = new ConcurrentLinkedQueue<>();

    /**
     * Create a client from its settings and remember it with the feature its properties belong to.
     *
     * @param settings   the client settings, to which the closing listener is added
     * @param properties the settings the client was made from
     * @return the client
     */
    public static MongoClient create(final MongoClientSettings.Builder settings, final BaseMongoDbProperties properties) {
        val registration = new Registration(label(properties));
        settings.applyToClusterSettings(builder -> builder.addClusterListener(registration));
        val client = MongoClients.create(settings.build());
        registration.client = new WeakReference<>(client);
        REGISTRATIONS.removeIf(Registration::isGone);
        REGISTRATIONS.add(registration);
        return client;
    }

    /**
     * The clients still in use.
     *
     * @return the clients, with the features they were made for
     */
    public static List<RegisteredClient> registered() {
        REGISTRATIONS.removeIf(Registration::isGone);
        return REGISTRATIONS.stream()
            .flatMap(registration -> Optional.ofNullable(registration.client.get())
                .map(client -> new RegisteredClient(client, registration.label))
                .stream())
            .toList();
    }

    /**
     * A name for the feature a client is made for, from the class of its settings, such as "Ticket Registry" for
     * {@code MongoDbTicketRegistryProperties} or "Passwordless Authentication Tokens" for
     * {@code PasswordlessAuthenticationMongoDbTokensProperties}; classes whose name does not read well have their own.
     *
     * @param properties the settings
     * @return the label
     */
    static String label(final BaseMongoDbProperties properties) {
        val type = properties.getClass().getSimpleName();
        val name = Strings.CS.removeEnd(Strings.CS.remove(type, "MongoDb"), "Properties");
        return LABELS.getOrDefault(type, StringUtils.defaultIfBlank(String.join(" ", WORD_BOUNDARY.split(name)), "MongoDb"));
    }

    @RequiredArgsConstructor
    private static final class Registration implements ClusterListener {
        private final String label;

        private volatile WeakReference<@Nullable MongoClient> client = new WeakReference<>(null);

        private volatile boolean closed;

        @Override
        public void clusterClosed(final ClusterClosedEvent event) {
            closed = true;
            REGISTRATIONS.remove(this);
        }

        boolean isGone() {
            return closed || client.get() == null;
        }
    }

    /**
     * A client in use.
     *
     * @param client the client
     * @param label  the feature it was made for
     */
    public record RegisteredClient(MongoClient client, String label) {
    }
}

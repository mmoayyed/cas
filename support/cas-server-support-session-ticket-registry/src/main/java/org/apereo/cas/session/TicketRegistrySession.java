package org.apereo.cas.session;

import module java.base;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.experimental.Delegate;
import org.springframework.session.MapSession;
import org.springframework.session.Session;

/**
 * An HTTP session kept in a transient session ticket. It records the names of the attributes a request sets or removes,
 * so that saving it writes only those and keeps what other requests stored in the meantime. The resources of a page,
 * such as its styles and scripts, load the session while the page itself is still being handled; written back whole,
 * their copies would undo what the page stored after they were read, such as the flow execution of a login form.
 * <p>
 * As with the session repositories of Spring Session, a value changed in place is saved only once it is set again.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@AllArgsConstructor(access = AccessLevel.PACKAGE)
public class TicketRegistrySession implements Session {
    @Delegate(types = {Session.class, StoredIdentity.class}, excludes = AttributeChanges.class)
    private final MapSession delegate;

    /**
     * Whether the session is in the ticket registry, as one found there or saved since it was created.
     */
    @Getter
    private boolean stored;

    /**
     * Names of the attributes set or removed since the session was loaded or last saved.
     */
    @Getter
    private final Set<String> changedAttributeNames = ConcurrentHashMap.newKeySet();

    @Override
    public void setAttribute(final String attributeName, final Object attributeValue) {
        delegate.setAttribute(attributeName, attributeValue);
        changedAttributeNames.add(attributeName);
    }

    @Override
    public void removeAttribute(final String attributeName) {
        delegate.removeAttribute(attributeName);
        changedAttributeNames.add(attributeName);
    }

    /**
     * Record that the session and its changes are in the ticket registry.
     */
    void markStored() {
        stored = true;
        changedAttributeNames.clear();
    }

    /**
     * The attribute changes this session records itself rather than leave to the delegate.
     */
    interface AttributeChanges {
        void setAttribute(String attributeName, Object attributeValue);

        void removeAttribute(String attributeName);
    }

    /**
     * The identifiers of the delegate that the repository reads and sets when it stores the session.
     */
    interface StoredIdentity {
        String getOriginalId();

        void setId(String id);
    }
}

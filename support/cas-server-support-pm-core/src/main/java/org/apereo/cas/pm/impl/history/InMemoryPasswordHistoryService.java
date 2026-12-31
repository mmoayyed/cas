package org.apereo.cas.pm.impl.history;

import module java.base;
import org.apereo.cas.pm.PasswordChangeRequest;
import lombok.val;
import org.apache.commons.lang3.Strings;

/**
 * This is {@link InMemoryPasswordHistoryService}.
 *
 * @author Misagh Moayyed
 * @since 6.1.0
 */
public class InMemoryPasswordHistoryService extends BasePasswordHistoryService {
    private final List<PasswordHistoryEntity> history = new ArrayList<>();

    @Override
    public boolean exists(final PasswordChangeRequest changeRequest) {
        val username = changeRequest.getUsername();
        val password = changeRequest.toPassword();
        val encodedPassword = encodePassword(password);
        return history
            .stream()
            .anyMatch(p -> Strings.CI.equals(p.getPassword(), encodedPassword) && Strings.CI.equals(p.getUsername(), username));
    }

    @Override
    public Collection<? extends PasswordHistoryEntity> fetchAll() {
        return new ArrayList<>(history);
    }

    @Override
    public Collection<? extends PasswordHistoryEntity> fetch(final String username) {
        return history
            .stream()
            .filter(p -> Strings.CI.equals(p.getUsername(), username))
            .collect(Collectors.toList());
    }

    @Override
    public boolean store(final PasswordChangeRequest changeRequest) {
        val username = changeRequest.getUsername();
        val password = changeRequest.toPassword();
        val encodedPassword = encodePassword(password);
        val entity = new PasswordHistoryEntity();
        entity.setUsername(username);
        entity.setPassword(encodedPassword);
        history.add(entity);
        return true;
    }

    @Override
    public void remove(final String username) {
        this.history.removeIf(p -> Strings.CI.equals(p.getUsername(), username));
    }

    @Override
    public void removeAll() {
        this.history.clear();
    }
}

package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.jspecify.annotations.Nullable;

/**
 * This is {@link BaseMappableThrottledSubmissionsStore}.
 *
 * @author Misagh Moayyed
 * @since 6.5.0
 */
public abstract class BaseMappableThrottledSubmissionsStore<T extends ThrottledSubmission>
    extends AbstractThrottledSubmissionsStore<T> {

    /**
     * The backend map that tracks the submission attempts.
     */
    protected final Map<String, T> backingMap;

    protected BaseMappableThrottledSubmissionsStore(final Map<String, T> backingMap, final CasConfigurationProperties casProperties) {
        super(casProperties);
        this.backingMap = backingMap;
    }

    @Override
    public void removeIf(final Predicate<T> condition) {
        backingMap.entrySet().removeIf(entry -> condition.test(entry.getValue()));
    }

    @Override
    public void remove(final String key) {
        backingMap.remove(key);
    }

    @Override
    public void put(final T submission) {
        backingMap.put(submission.getKey(), submission);
    }

    @Override
    public boolean contains(final String key) {
        return backingMap.containsKey(key);
    }

    @Override
    public @Nullable T get(final String key) {
        return backingMap.get(key);
    }

    @Override
    public Stream<T> entries() {
        return backingMap.values().stream();
    }

    @Override
    public void clear() {
        backingMap.clear();
    }
}

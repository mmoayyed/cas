package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import lombok.val;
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
    public long count() {
        return backingMap.size();
    }

    @Override
    public void put(final T submission) {
        backingMap.put(submission.getKey(), keyed(submission));
    }

    /**
     * Record the failure with one atomic update of the key's entry, counted with the failures of its window and keeping
     * a lock still open for it.
     *
     * @param submission the failure, without a lock
     * @param reservedAt when the attempt was reserved, or null when it was not
     */
    @Override
    public void recordFailure(final T submission, final @Nullable ZonedDateTime reservedAt) {
        backingMap.compute(submission.getKey(), (_, existing) -> keyed(ThrottledSubmissionsStore.mergedFailure(submission, existing,
            getFailureRange(submission), reservedAt, getReservationTimeout())));
    }

    /**
     * Reserve the attempt with one atomic update of the key's entry.
     *
     * @param submission the attempt
     * @param threshold  the most attempts a window may count
     * @return true if the attempt was counted
     */
    @Override
    public boolean reserve(final T submission, final int threshold) {
        val counted = new AtomicBoolean();
        backingMap.compute(submission.getKey(), (_, existing) -> {
            val reserved = ThrottledSubmissionsStore.reserved(submission, existing, threshold, getFailureRange(submission), getReservationTimeout());
            counted.set(reserved != null);
            return reserved != null ? keyed(reserved) : existing;
        });
        return counted.get();
    }

    /**
     * Give the attempt's count back with one atomic update of the key's entry, removing an entry left counting nothing.
     *
     * @param submission the attempt
     */
    @Override
    public void giveBack(final T submission) {
        backingMap.computeIfPresent(submission.getKey(),
            (_, existing) -> ThrottledSubmissionsStore.givenBack(existing, submission.getValue(), getReservationTimeout()));
    }

    /**
     * Lock the key with one atomic update of its entry, unless a lock is still open for it.
     *
     * @param submission the submission whose key to lock
     * @param expiration the end of the lock
     * @return the locked record when this call turned the key's failures into a throttle, or null otherwise
     */
    @Override
    public @Nullable T lock(final T submission, final ZonedDateTime expiration) {
        val locked = new AtomicReference<@Nullable T>();
        backingMap.compute(submission.getKey(), (_, existing) -> {
            val result = Optional.ofNullable(ThrottledSubmissionsStore.lockedUntil(submission, existing, expiration))
                .map(this::keyed)
                .orElse(null);
            locked.set(result != null && ThrottledSubmissionsStore.isFirstLock(submission, existing) ? result : null);
            return result != null ? result : existing;
        });
        return locked.get();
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

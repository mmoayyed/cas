package org.apereo.cas.throttle;

import module java.base;
import org.apereo.cas.web.support.ThrottledSubmission;
import org.apereo.cas.web.support.ThrottledSubmissionsStore;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;

/**
 * This is {@link ThrottledSubmissionsStatistics}, which counts the records of the throttle store, all of them and the
 * locked ones, for the health check and the metrics of authentication throttling. Counting can read every record of a
 * store that cannot count otherwise, so counts are kept for a few seconds and shared by checks in quick succession; a
 * store that cannot be read is remembered as such for as long, so that checks in quick succession do not each wait on
 * it again.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@RequiredArgsConstructor
public class ThrottledSubmissionsStatistics {
    private static final Duration COUNTS_LIFETIME = Duration.ofSeconds(15);

    private final ObjectProvider<ThrottledSubmissionsStore<ThrottledSubmission>> throttledSubmissionsStore;

    private final AtomicReference<Counted> counted = new AtomicReference<>();

    @Setter
    private Clock clock = Clock.systemUTC();

    /**
     * The counts of the store, counted again once they, or the failure to count them, are older than a few seconds.
     *
     * @return the counts
     * @throws RuntimeException the failure to read the store, as it was last counted
     */
    public Counts getCounts() {
        val now = Instant.now(clock);
        val latest = Optional.ofNullable(counted.get())
            .filter(entry -> entry.at().plus(COUNTS_LIFETIME).isAfter(now))
            .orElseGet(() -> {
                val fresh = count();
                counted.set(fresh);
                return fresh;
            });
        if (latest.failure() != null) {
            throw latest.failure();
        }
        return Objects.requireNonNull(latest.counts());
    }

    /**
     * How many records the store keeps, or not a number when the store cannot be read.
     *
     * @return the number of records
     */
    public double getRecords() {
        try {
            return getCounts().records();
        } catch (Exception _) {
            return Double.NaN;
        }
    }

    /**
     * How many records are locked, or not a number when the store cannot be read.
     *
     * @return the number of locked records
     */
    public double getLockedRecords() {
        try {
            return getCounts().locked();
        } catch (Exception _) {
            return Double.NaN;
        }
    }

    /**
     * The counts of the store.
     *
     * @param store   the kind of store
     * @param records how many records it keeps
     * @param locked  how many of them are locked
     * @param counted when they were counted
     */
    public record Counts(String store, long records, long locked, Instant counted) {
    }

    /**
     * Count the records of the store, or remember the failure to read it, as of the time counting finished, so that a
     * store slow to count or to fail is not read again as soon as it answered.
     *
     * @return the counts, or the failure
     */
    private Counted count() {
        try {
            val store = throttledSubmissionsStore.getObject();
            val records = store.count();
            val locked = store.countLocked();
            val now = Instant.now(clock);
            return new Counted(new Counts(store.getClass().getSimpleName(), records, locked, now), null, now);
        } catch (final Exception e) {
            return new Counted(null, e instanceof final RuntimeException failure ? failure : new IllegalStateException(e), Instant.now(clock));
        }
    }

    /**
     * The latest counting of the store.
     *
     * @param counts  the counts, when the store could be read
     * @param failure the failure to read the store, otherwise
     * @param at      when counting the store finished
     */
    private record Counted(@Nullable Counts counts, @Nullable RuntimeException failure, Instant at) {
    }
}

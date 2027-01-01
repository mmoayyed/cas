package org.apereo.cas.util.lock;

import module java.base;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * A {@link Lock} that never blocks: every attempt to acquire it succeeds and releasing it does nothing.
 * It keeps no state, so a single instance is shared.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class PassThroughLock implements Lock {
    /**
     * The shared instance.
     */
    public static final Lock INSTANCE = new PassThroughLock();

    @Override
    public void lock() {
    }

    @Override
    public void lockInterruptibly() {
    }

    @Override
    public boolean tryLock() {
        return true;
    }

    @Override
    public boolean tryLock(final long time, final TimeUnit unit) {
        return true;
    }

    @Override
    public void unlock() {
    }

    @Override
    public Condition newCondition() {
        throw new UnsupportedOperationException("Conditions are not supported by a pass-through lock");
    }
}

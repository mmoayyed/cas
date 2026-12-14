package org.apereo.cas.util.concurrent;

import module java.base;
import org.apereo.cas.util.LoggingUtils;
import org.apereo.cas.util.function.FunctionUtils;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jooq.lambda.fi.lang.CheckedRunnable;
import org.jooq.lambda.fi.util.function.CheckedConsumer;
import org.jooq.lambda.fi.util.function.CheckedSupplier;

/**
 * This is {@link CasReentrantLock}.
 * <p>
 * When a method is synchronized, only one thread would be allowed to enter that method at a time.
 * If you are using a virtual thread in this scenario, when the thread is moved to BLOCKED state,
 * ideally it should relinquish its control of the underlying OS thread and move back to the heap memory.
 * However in the current virtual thread implementation, when a virtual thread gets
 * BLOCKED because of synchronized method (or block), it will not relinquish its control over the underlying
 * OS thread. Thus, you would not gain the benefits of switching to virtual threads.
 * <p>
 * The following components provides an alternative to synchronized locking with {@link ReentrantLock}.
 * <p>
 * A lock made by {@link #readWrite()} is the write lock of a {@link ReentrantReadWriteLock}: every method takes it
 * exclusively as before, while {@link #read(Supplier)} takes its read lock, which any number of readers hold at once.
 * Use it where reads are frequent and changes rare, such as an index that lookups read on every request.
 *
 * @author Misagh Moayyed
 * @since 7.0.0
 */
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public class CasReentrantLock {
    private static final int LOCK_TIMEOUT_SECONDS = 5;

    private final Lock lock;

    private final Lock readLock;

    public CasReentrantLock() {
        this(new ReentrantLock());
    }

    private CasReentrantLock(final Lock lock) {
        this(lock, lock);
    }

    /**
     * A lock whose readers share it: {@link #read(Supplier)} lets them in together, and they wait only while a thread
     * holds the lock through any other method. A thread that holds the lock may also read, but a reader must not ask
     * for the lock itself, which would wait for its own read to end.
     *
     * @return the lock
     */
    public static CasReentrantLock readWrite() {
        val readWriteLock = new ReentrantReadWriteLock();
        return new CasReentrantLock(readWriteLock.writeLock(), readWriteLock.readLock());
    }

    /**
     * Acquire the lock for reading without a timeout, execute the supplier and release it. Readers of a lock made by
     * {@link #readWrite()} hold it together; any other lock is taken exclusively, as by {@link #execute(Supplier)}.
     *
     * @param supplier the supplier
     * @param <T>      the result type
     * @return the supplied result
     */
    public <T> T read(final Supplier<T> supplier) {
        readLock.lock();
        try {
            return supplier.get();
        } finally {
            readLock.unlock();
        }
    }

    /**
     * Acquire the lock without a timeout, execute the supplier and release the lock.
     *
     * @param supplier the supplier
     * @param <T> the result type
     * @return the supplied result
     */
    public <T> T execute(final Supplier<T> supplier) {
        lock.lock();
        try {
            return supplier.get();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Acquire the lock without a timeout, execute the action and release the lock.
     *
     * @param action the action
     */
    public void execute(final Runnable action) {
        execute(() -> {
            action.run();
            return null;
        });
    }

    /**
     * Acquire the lock without a timeout, execute the supplier and release the lock.
     * Unlike {@link #tryLock(CheckedSupplier)}, this method waits for the lock to
     * become available and so never reports a result of {@code null} to indicate
     * that the lock could not be acquired in time.
     *
     * @param <T>      the type parameter
     * @param supplier the supplier
     * @return the supplied result
     */
    public <T> T executeAndThrow(final CheckedSupplier<T> supplier) {
        lock.lock();
        try {
            return supplier.get();
        } catch (final Throwable e) {
            LoggingUtils.error(LOGGER, e);
            throw new RuntimeException(e);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Acquires the lock if it is not held by another thread within the given
     * waiting time and the current thread has not been
     * {@linkplain Thread#interrupt interrupted}.
     *
     * @return true or false
     */
    public boolean tryLock() {
        return FunctionUtils.doAndHandle(
            () -> lock.tryLock(LOCK_TIMEOUT_SECONDS, TimeUnit.SECONDS),
            e -> {
                LoggingUtils.error(LOGGER, e);
                Thread.currentThread().interrupt();
                return false;
            }).get();
    }

    /**
     * Acquires the lock if it is not held by another thread within the given
     * waiting time and the current thread has not been
     * {@linkplain Thread#interrupt interrupted}. Then, execute the given supplier.
     *
     * @param <T>      the type parameter
     * @param supplier the supplier
     * @return the result of the supplier
     */
    public <T> T tryLock(final CheckedSupplier<T> supplier) {
        if (tryLock()) {
            try {
                return supplier.get();
            } catch (final Throwable e) {
                LoggingUtils.error(LOGGER, e);
                throw new RuntimeException(e);
            } finally {
                unlock();
            }
        }
        return null;
    }

    /**
     * Acquires the lock if it is not held by another thread within the given
     * waiting time and the current thread has not been
     * {@linkplain Thread#interrupt interrupted}. Then, execute the given consumer.
     *
     * @param <T>      the type parameter
     * @param consumer the consumer
     */
    public <T> void tryLock(final CheckedConsumer<T> consumer) {
        if (tryLock()) {
            try {
                consumer.accept(null);
            } catch (final Throwable e) {
                LoggingUtils.error(LOGGER, e);
                throw new RuntimeException(e);
            } finally {
                unlock();
            }
        }
    }

    /**
     * Acquires the lock if it is not held by another thread within the given
     * waiting time and the current thread has not been
     * {@linkplain Thread#interrupt interrupted}. Then, execute the given runnable.
     *
     * @param <T>      the type parameter
     * @param consumer the consumer
     */
    public <T> void tryLock(final CheckedRunnable consumer) {
        if (tryLock()) {
            try {
                consumer.run();
            } catch (final Throwable e) {
                LoggingUtils.error(LOGGER, e);
                throw new RuntimeException(e);
            } finally {
                unlock();
            }
        }
    }

    /**
     * Attempts to release this lock.
     */
    public void unlock() {
        lock.unlock();
    }
}

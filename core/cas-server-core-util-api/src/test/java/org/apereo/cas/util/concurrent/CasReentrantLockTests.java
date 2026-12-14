package org.apereo.cas.util.concurrent;

import module java.base;
import lombok.val;
import org.jooq.lambda.Unchecked;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * This is {@link CasReentrantLockTests}.
 *
 * @author Misagh Moayyed
 * @since 8.1.0
 */
@Tag("Utility")
class CasReentrantLockTests {
    @Test
    void verifyReentrantExecution() {
        val lock = new CasReentrantLock();
        val result = new AtomicReference<String>();
        lock.execute(() -> {
            result.set(lock.execute(() -> "result"));
        });
        assertEquals("result", result.get());
    }

    @Test
    void verifyReleaseAfterFailure() throws Exception {
        val lock = new CasReentrantLock();
        val failure = new IllegalStateException("test failure");
        val supplier = (Supplier<String>) () -> {
            throw failure;
        };
        assertSame(failure, assertThrows(IllegalStateException.class, () -> lock.execute(supplier)));
        try (val executor = Executors.newVirtualThreadPerTaskExecutor()) {
            val result = executor.submit(() -> lock.tryLock(() -> "released"));
            assertEquals("released", result.get(10, TimeUnit.SECONDS));
        }
    }

    /**
     * The holder is released only once the queued caller has been observed to be waiting on it,
     * so the queuing is established by the latches rather than by how long the holder takes.
     *
     * @throws Exception in case the tasks cannot be started or joined
     */
    @Test
    void verifyCheckedExecutionQueuesBehindTheHolder() throws Exception {
        val lock = new CasReentrantLock();
        val acquired = new CountDownLatch(1);
        val release = new CountDownLatch(1);
        try (val executor = Executors.newVirtualThreadPerTaskExecutor()) {
            val holder = executor.submit(() -> lock.executeAndThrow(() -> {
                acquired.countDown();
                release.await();
                return "held";
            }));
            assertTrue(acquired.await(30, TimeUnit.SECONDS));
            val queued = executor.submit(() -> lock.executeAndThrow(() -> "queued"));
            assertThrows(TimeoutException.class, () -> queued.get(250, TimeUnit.MILLISECONDS));
            release.countDown();
            assertEquals("held", holder.get(30, TimeUnit.SECONDS));
            assertEquals("queued", queued.get(30, TimeUnit.SECONDS));
        }
    }

    /**
     * The only wall-clock this test spends is the lock's own acquisition timeout, which is the
     * behaviour under test; the holder waits on a latch rather than on a duration.
     *
     * @throws Exception in case the tasks cannot be started or joined
     */
    @Test
    void verifyTryLockYieldsNullBeyondTimeout() throws Exception {
        val lock = new CasReentrantLock();
        val acquired = new CountDownLatch(1);
        val release = new CountDownLatch(1);
        try (val executor = Executors.newVirtualThreadPerTaskExecutor()) {
            val holder = executor.submit(() -> lock.executeAndThrow(() -> {
                acquired.countDown();
                release.await();
                return "held";
            }));
            assertTrue(acquired.await(30, TimeUnit.SECONDS));
            val contended = executor.submit(() -> lock.tryLock(() -> "contended"));
            assertNull(contended.get(30, TimeUnit.SECONDS));
            release.countDown();
            assertEquals("held", holder.get(30, TimeUnit.SECONDS));
        }
    }

    /**
     * Readers of a read-write lock hold it together, and a change waits until they are done; the waiting is established
     * by latches rather than by durations.
     *
     * @throws Exception in case the tasks cannot be started or joined
     */
    @Test
    void verifyReadersShareReadWriteLock() throws Exception {
        val lock = CasReentrantLock.readWrite();
        val inside = new CountDownLatch(2);
        val release = new CountDownLatch(1);
        try (val executor = Executors.newVirtualThreadPerTaskExecutor()) {
            val readers = Stream.of("first", "second")
                .map(name -> executor.submit(() -> lock.read(() -> {
                    inside.countDown();
                    return Unchecked.supplier(() -> release.await(30, TimeUnit.SECONDS) ? name : null).get();
                })))
                .toList();
            assertTrue(inside.await(30, TimeUnit.SECONDS));
            val change = executor.submit(() -> lock.execute(() -> "changed"));
            assertThrows(TimeoutException.class, () -> change.get(250, TimeUnit.MILLISECONDS));
            release.countDown();
            assertEquals("changed", change.get(30, TimeUnit.SECONDS));
            assertEquals("first", readers.getFirst().get(30, TimeUnit.SECONDS));
            assertEquals("second", readers.getLast().get(30, TimeUnit.SECONDS));
        }
        assertEquals("read", lock.execute(() -> lock.read(() -> "read")));
    }

    @Test
    void verifyReadOfExclusiveLock() throws Exception {
        val lock = new CasReentrantLock();
        val acquired = new CountDownLatch(1);
        val release = new CountDownLatch(1);
        try (val executor = Executors.newVirtualThreadPerTaskExecutor()) {
            val holder = executor.submit(() -> lock.executeAndThrow(() -> {
                acquired.countDown();
                release.await();
                return "held";
            }));
            assertTrue(acquired.await(30, TimeUnit.SECONDS));
            val reader = executor.submit(() -> lock.read(() -> "read"));
            assertThrows(TimeoutException.class, () -> reader.get(250, TimeUnit.MILLISECONDS));
            release.countDown();
            assertEquals("held", holder.get(30, TimeUnit.SECONDS));
            assertEquals("read", reader.get(30, TimeUnit.SECONDS));
        }
    }

    @Test
    void verifyCheckedExecutionReleasesAfterFailure() {
        val lock = new CasReentrantLock();
        assertThrows(RuntimeException.class, () -> lock.executeAndThrow(() -> {
            throw new IOException("test failure");
        }));
        assertEquals("released", lock.executeAndThrow(() -> "released"));
    }

    @Test
    void verifyConcurrentExecution() throws Exception {
        val lock = new CasReentrantLock();
        val count = new int[1];
        val barrier = new CyclicBarrier(20);
        try (val executor = Executors.newVirtualThreadPerTaskExecutor()) {
            val tasks = new ArrayList<Future<?>>();
            for (var i = 0; i < 20; i++) {
                tasks.add(executor.submit(() -> {
                    for (var j = 0; j < 100; j++) {
                        barrier.await(5, TimeUnit.SECONDS);
                        lock.execute(() -> {
                            count[0]++;
                        });
                    }
                    return null;
                }));
            }
            for (val task : tasks) {
                task.get(5, TimeUnit.SECONDS);
            }
        }
        assertEquals(2000, count[0]);
    }
}

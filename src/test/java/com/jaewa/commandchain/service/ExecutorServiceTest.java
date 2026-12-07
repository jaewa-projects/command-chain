package com.jaewa.commandchain.service;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutorServiceTest {

    @AfterEach
    void tearDown() {
        ExecutorService.reset();
    }

    // Regression: the default pool used non-daemon threads, which kept the JVM alive for
    // the cached pool's keep-alive time after the application was done.
    @Test
    void testDefaultThreadsAreDaemonAndNamed() throws Exception {
        CompletableFuture<Thread> thread = new CompletableFuture<>();
        ExecutorService.execute(() -> thread.complete(Thread.currentThread()));

        Thread worker = thread.get(5, TimeUnit.SECONDS);
        assertTrue(worker.isDaemon());
        assertTrue(worker.getName().startsWith("command-chain-"));
    }

    @Test
    void testCustomSupplierIsUsed() throws Exception {
        AtomicInteger executed = new AtomicInteger();
        ExecutorService.setExecutorSupplier(() -> r -> {
            executed.incrementAndGet();
            r.run();
        });

        ExecutorService.execute(() -> { });

        assertEquals(1, executed.get());
    }

    // Regression: replacing the supplier dropped the default pool without shutting it down.
    @Test
    void testReplacingTheDefaultExecutorShutsItDown() throws Exception {
        CompletableFuture<Thread> thread = new CompletableFuture<>();
        ExecutorService.execute(() -> thread.complete(Thread.currentThread()));
        Thread worker = thread.get(5, TimeUnit.SECONDS);

        ExecutorService.setExecutorSupplier(() -> Runnable::run);

        worker.join(TimeUnit.SECONDS.toMillis(5));
        assertFalse(worker.isAlive());
    }

    @Test
    void testCustomExecutorIsNotShutDownWhenReplaced() {
        java.util.concurrent.ExecutorService custom = Executors.newSingleThreadExecutor();
        try {
            ExecutorService.setExecutorSupplier(() -> custom);
            ExecutorService.execute(() -> { });

            ExecutorService.setExecutorSupplier(() -> Runnable::run);

            assertFalse(custom.isShutdown());
        } finally {
            custom.shutdownNow();
        }
    }

    // Regression: the lazy initialization was not synchronized, so concurrent first uses
    // could create more than one executor.
    @Test
    void testConcurrentFirstUseCreatesOneExecutor() throws Exception {
        AtomicInteger created = new AtomicInteger();
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService.setExecutorSupplier(() -> {
            created.incrementAndGet();
            try {
                release.await(100, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return (Executor) Runnable::run;
        });

        Thread[] threads = new Thread[8];
        for (int i = 0; i < threads.length; i++) {
            threads[i] = new Thread(() -> ExecutorService.execute(() -> { }));
            threads[i].start();
        }
        for (Thread t : threads) {
            t.join(5_000);
        }

        assertEquals(1, created.get());
    }

    @Test
    void testNullSupplierIsRejected() {
        assertThrows(NullPointerException.class, () -> ExecutorService.setExecutorSupplier(null));
    }
}

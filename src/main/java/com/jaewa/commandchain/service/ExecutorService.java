package com.jaewa.commandchain.service;

import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;


/**
 * <h2>ExecutorService</h2>
 * <p>
 * Provides a simple utility class for executing tasks asynchronously using an underlying
 * {@link Executor}. By default, it uses a cached thread pool of daemon threads named
 * {@code command-chain-N}: being daemon, they never keep the JVM alive once the application
 * is done. The default pool is unbounded; use {@link #setExecutorSupplier(Supplier)} to
 * provide a bounded or otherwise customized executor.
 * </p>
 * <p>
 * It allows for convenient execution of {@link Runnable} tasks without the need to explicitly manage
 * the lifecycle or configuration of the executor.
 * </p>
 * <p>
 * This class cannot be instantiated directly and only provides static methods for task execution.
 * </p>
 */
public class ExecutorService {

    private static final Supplier<Executor> DEFAULT_SUPPLIER = ExecutorService::newDefaultExecutor;

    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger();

    private static volatile Supplier<Executor> executorSupplier = DEFAULT_SUPPLIER;

    private static volatile Executor executor = null;

    private ExecutorService() {
    }

    private static Executor newDefaultExecutor() {
        return Executors.newCachedThreadPool(r -> {
            Thread thread = new Thread(r, "command-chain-" + THREAD_COUNTER.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    private static Executor getExecutor() {
        Executor current = executor;
        if (current == null) {
            synchronized (ExecutorService.class) {
                current = executor;
                if (current == null) {
                    current = executorSupplier.get();
                    executor = current;
                }
            }
        }
        return current;
    }

    /**
     * Sets the supplier responsible for creating the executor instance used by the service.
     * This allows customization of the executor implementation, ensuring flexibility
     * in how tasks are executed asynchronously.
     * Note: Changing the executor supplier affects all subsequent task executions.
     * If the executor in use is the default one, it is shut down gracefully (tasks already
     * submitted still complete); an executor provided by a custom supplier is never shut down,
     * since its lifecycle belongs to the caller.
     *
     * @param executorSupplier a {@link Supplier} of {@link Executor} instances; must not be null
     */
    public static void setExecutorSupplier(Supplier<Executor> executorSupplier) {
        Objects.requireNonNull(executorSupplier, "executorSupplier");
        synchronized (ExecutorService.class) {
            shutdownIfDefault();
            ExecutorService.executorSupplier = executorSupplier;
            executor = null;
        }
    }

    /**
     * Restores the default executor supplier. Intended for tests.
     */
    static void reset() {
        setExecutorSupplier(DEFAULT_SUPPLIER);
    }

    private static void shutdownIfDefault() {
        if (executorSupplier == DEFAULT_SUPPLIER && executor instanceof java.util.concurrent.ExecutorService) {
            ((java.util.concurrent.ExecutorService) executor).shutdown();
        }
    }

    /**
     * <p>
     * Executes a given task asynchronously using the underlying executor.
     * </p>
     *
     * @param runnable the task to be executed; must not be null
     */
    public static void execute(Runnable runnable) {
        getExecutor().execute(runnable);
    }
}

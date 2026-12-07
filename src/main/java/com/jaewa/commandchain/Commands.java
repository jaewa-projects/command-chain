package com.jaewa.commandchain;

import com.jaewa.commandchain.service.ExecutorService;
import java.awt.EventQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import javax.swing.SwingUtilities;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;


/**
 * <h2>Commands</h2>
 * <p>
 * Utility class that provides decorator methods for wrapping and enhancing commands.
 * This class does not directly generate commands but instead provides decorators that
 * add capabilities such as asynchronous execution, event queue dispatch, interruption
 * handling, and error safety to existing commands.
 * </p>
 * <p>
 * The decorators enable the composition of enhanced command behaviors into command chains
 * and provide helper methods to handle thread context and error propagation.
 * </p>
 * <p>
 * This class cannot be instantiated and only provides static methods.
 * </p>
 *
 * <h3>Key Features:</h3>
 * <ul>
 *   <li>Wraps <code>Command</code> instances into <code>AsyncCommand</code> for asynchronous execution.</li>
 *   <li>Wraps <code>Runnable</code> instances into <code>AsyncCommand</code> for integration into command chains.</li>
 *   <li>Ensures commands and failure handlers execute on the AWT Event Dispatch Thread.</li>
 *   <li>Wraps <code>FailureHandler</code> instances into <code>AsyncFailureHandler</code> for asynchronous error handling.</li>
 *   <li>Provides internal decorators for error safety and interruption handling.</li>
 * </ul>
 */
public class Commands {

    private static final Logger LOGGER = LoggerFactory.getLogger(Commands.class);

    private Commands() {

    }

    /**
     * Creates an asynchronous wrapper around a given <code>Command</code> instance, enabling it
     * to participate as an <code>AsyncCommand</code> in an asynchronous command chain.
     * The returned <code>AsyncCommand</code> executes the provided <code>Command</code> and then
     * progresses or terminates the chain based on the execution outcome.
     * If the command executes successfully, the chain's <code>CommandChain.next()</code>
     * method is called to proceed to the next command in the chain. If the command throws
     * an exception, the <code>CommandChain.fail(Throwable)</code> method is called with
     * the exception, failing the chain execution.
     *
     * @param cmd the <code>Command</code> to be adapted and executed as part of an asynchronous chain
     * @return an <code>AsyncCommand</code> that executes the given <code>Command</code> within an
     * asynchronous command chain
     */
    public static AsyncCommand async(Command cmd) {
        return (ctx, chain) -> {
            runCatching(() -> {
                cmd.execute(ctx);
                chain.next();
            }, chain::fail);
        };
    }

    /**
     * Creates an {@code AsyncCommand} that wraps the provided {@code CompletableFuture}.
     * The returned asynchronous command participates in the asynchronous command execution chain.
     * Upon completion of the given future, the chain either progresses to the next command or fails,
     * depending on whether the future completed successfully or exceptionally.
     * If the future completes normally, the chain's {@code CommandChain.next()} method is invoked
     * to proceed to the next command. If the future completes with an exception, the chain's
     * {@code CommandChain.fail(Throwable)} method is invoked with the exception.
     *
     * @param future the {@code CompletableFuture} whose completion determines the execution flow
     *               in the asynchronous command chain
     * @return an {@code AsyncCommand} that integrates the given {@code CompletableFuture} into
     * the asynchronous command chain
     */
    public static AsyncCommand async(CompletableFuture<?> future) {
        return (ctx, chain) -> future.whenComplete((v, e) -> {
            if (e != null) {
                chain.fail(unwrap(e));
            } else {
                chain.next();
            }
        });
    }

    /**
     * Creates an asynchronous wrapper around a given <code>Runnable</code> instance, enabling it
     * to participate as an <code>AsyncCommand</code> in an asynchronous command chain.
     * The returned <code>AsyncCommand</code> executes the provided <code>Runnable</code> and then
     * progresses or terminates the chain based on the execution outcome.
     * The <code>Runnable.run()</code> method is executed within the asynchronous chain execution
     * context. If the execution completes without throwing exceptions, the chain's
     * <code>CommandChain.next()</code> method is invoked to proceed to the next command.
     * If an exception is thrown during execution, the <code>CommandChain.fail(Throwable)</code>
     * method is called with the exception, thereby failing the chain execution.
     *
     * @param runnable the <code>Runnable</code> to be adapted and executed as part of an asynchronous chain
     * @return an <code>AsyncCommand</code> that executes the given <code>Runnable</code> within an
     * asynchronous command chain
     */
    public static AsyncCommand async(Runnable runnable) {
        return async((Command) ctx -> runnable.run());
    }

    /**
     * Ensures that the given <code>AsyncCommand</code> is executed on the AWT Event Dispatch Thread.
     * If the current thread is the Event Dispatch Thread, the command is executed immediately.
     * Otherwise, it schedules the command to be executed asynchronously on the Event Dispatch Thread.
     *
     * @param cmd the <code>AsyncCommand</code> to be executed on the Event Dispatch Thread, ensuring
     *            proper thread safety when interacting with UI components or other event-thread-specific
     *            operations
     * @return a new <code>AsyncCommand</code> that wraps the given <code>AsyncCommand</code> and ensures
     * its execution on the Event Dispatch Thread
     */
    public static AsyncCommand onEventQueue(AsyncCommand cmd) {
        return (ctx, chain) -> {
            if (EventQueue.isDispatchThread()) {
                cmd.execute(ctx, chain);
            } else {
                SwingUtilities.invokeLater(() -> runCatching(() -> cmd.execute(ctx, chain), chain::fail));
            }
        };
    }

    /**
     * Ensures that the provided <code>AsyncFailureHandler</code> is executed on the AWT Event Dispatch Thread.
     * If the current thread is the Event Dispatch Thread, the handler is executed immediately.
     * Otherwise, the handler is scheduled to execute asynchronously on the Event Dispatch Thread.
     *
     * @param h the <code>AsyncFailureHandler</code> to be executed on the Event Dispatch Thread, ensuring
     *          thread safety when interacting with UI components or other event-thread-specific operations
     * @return a new <code>AsyncFailureHandler</code> that wraps the given <code>AsyncFailureHandler</code> and ensures its
     * execution on the Event Dispatch Thread
     */
    public static AsyncFailureHandler onEventQueue(AsyncFailureHandler h) {
        return (e, chain) -> {
            if (EventQueue.isDispatchThread()) {
                h.execute(e, chain);
            } else {
                SwingUtilities.invokeLater(() -> runCatching(() -> h.execute(e, chain), chain::fail));
            }
        };
    }

    /**
     * Creates an asynchronous wrapper that ensures the command is executed on the Event Queue.
     *
     * @param h the failure handler
     * @return the asynchronous failure handler
     */
    public static AsyncFailureHandler onEventQueue(FailureHandler h) {
        return onEventQueue(async(h));
    }

    /**
     * Ensures that the given <code>Command</code> is adapted into an <code>AsyncCommand</code>
     * and scheduled to execute on the AWT Event Dispatch Thread.
     * <p>
     * The method converts the provided <code>Command</code> into an asynchronous wrapper
     * using <code>async(Command)</code>, and then guarantees its execution on the
     * Event Dispatch Thread by passing it to the overloaded method <code>onEventQueue(AsyncCommand)</code>.
     * This ensures thread safety for operations that interact with UI components
     * or require event-thread-specific handling.
     *
     * @param cmd the <code>Command</code> to be adapted and executed on the Event Dispatch Thread
     * @return an <code>AsyncCommand</code> that wraps the given <code>Command</code> and
     * ensures its execution on the Event Dispatch Thread
     */
    public static AsyncCommand onEventQueue(Command cmd) {
        return onEventQueue(async(cmd));
    }

    /**
     * Creates an asynchronous wrapper around a given <code>FailureHandler</code> instance, enabling it
     * to participate as an <code>AsyncFailureHandler</code> in an asynchronous command chain.
     * The returned <code>AsyncFailureHandler</code> executes the provided <code>FailureHandler</code> and then
     * progresses or terminates the chain based on the execution outcome.
     * If the failure handler executes successfully, the chain's <code>CommandChain.next()</code>
     * method is called to proceed to the next command in the chain. If the failure handler throws
     * an exception, the <code>CommandChain.fail(Throwable)</code> method is called with the exception,
     * failing the chain execution.
     *
     * @param cmd the <code>FailureHandler</code> to be adapted and executed as part of an asynchronous chain
     * @return an <code>AsyncFailureHandler</code> that executes the given <code>FailureHandler</code> within an
     * asynchronous command chain
     */
    public static AsyncFailureHandler async(FailureHandler cmd) {
        return (e, chain) -> {
            runCatching(() -> {
                cmd.execute(e);
                chain.next();
            }, chain::fail);
        };
    }

    /**
     * Creates an asynchronous command that executes the given {@code Runnable} without
     * interrupting the progression of the asynchronous command chain.
     * This method is typically used to "wiretap" the chain, allowing the provided
     * {@code Runnable} to execute in parallel with the chain's flow.
     * The {@code Runnable.run()} method is executed asynchronously, and the chain
     * invocation proceeds immediately regardless of the completion of the {@code Runnable}.
     *
     * @param runnable the {@code Runnable} to be executed alongside the command chain
     * @return an {@code AsyncCommand} that executes the given {@code Runnable} asynchronously
     * without altering the chain's progression
     */
    public static AsyncCommand wireTap(Runnable runnable) {
        return (ctx, chain) -> {
            ExecutorService.execute(runnable);
            chain.next();
        };
    }

    /**
     * Creates an asynchronous command that extracts data from the provided context using the given
     * dataExtractor function, passes the extracted data to the specified runnable for processing,
     * and then continues with the next command in the chain.
     * The {@code Consumer.accept(data)} method is executed asynchronously, and the chain
     * invocation proceeds immediately regardless of the completion of the {@code Consumer}.
     *
     * @param <T>           the type of data to be extracted and processed
     * @param dataExtractor a function that extracts data of type T from the provided context
     * @param runnable      a consumer that processes the extracted data asynchronously
     * @return an instance of AsyncCommand that encapsulates the wiretap behavior
     */
    public static <T> AsyncCommand wireTap(Function<Context, T> dataExtractor, Consumer<T> runnable) {
        return (ctx, chain) -> {
            T data = dataExtractor.apply(ctx);
            ExecutorService.execute(() -> runnable.accept(data));
            chain.next();
        };
    }

    /**
     * Creates a conditional command that executes the {@code trueCommand} if the condition is met.
     * Otherwise, it immediately proceeds to the next command in the chain.
     *
     * @param condition   the condition to evaluate
     * @param trueCommand the command to execute if the condition is true
     * @return a conditional {@link AsyncCommand}
     */
    public static AsyncCommand conditional(Predicate<Context> condition, AsyncCommand trueCommand) {
        return conditional(condition, trueCommand, (ctx, chain) -> chain.next());
    }

    /**
     * Creates a conditional command that executes {@code trueCommand} if the condition is met,
     * or {@code falseCommand} otherwise.
     *
     * @param condition    the condition to evaluate
     * @param trueCommand  the command to execute if the condition is true
     * @param falseCommand the command to execute if the condition is false
     * @return a conditional {@link AsyncCommand}
     */
    public static AsyncCommand conditional(Predicate<Context> condition, AsyncCommand trueCommand, AsyncCommand falseCommand) {
        return (ctx, chain) -> {
            if (condition.test(ctx)) {
                trueCommand.execute(ctx, chain);
            } else {
                falseCommand.execute(ctx, chain);
            }
        };
    }

    /**
     * Logs the execution of an asynchronous command with a specified name and default log level.
     *
     * @param name the name associated with the command, used for logging purposes
     * @param cmd  the asynchronous command to be logged and executed
     * @return the asynchronous command wrapped with logging behavior
     */
    public static AsyncCommand logged(String name, AsyncCommand cmd) {
        return logged(name, Level.INFO, cmd);
    }

    /**
     * Wraps an {@code AsyncCommand} with logging functionality. Logs, at the specified level,
     * when the command starts and when it actually completes, i.e. when it calls
     * {@link CommandChain#next()} or {@link CommandChain#fail(Throwable)}, which for an
     * asynchronous command can be well after {@code execute} returns.
     * The returned command's {@code toString()} is {@code name}, so the executor's own logs
     * show it too.
     *
     * @param name  the name of the command to be logged
     * @param level the logging level at which to log the command execution
     * @param cmd   the {@code AsyncCommand} to be executed and logged
     * @return a new {@code AsyncCommand} that includes the logging around the execution
     */
    public static AsyncCommand logged(String name, Level level, AsyncCommand cmd) {
        return new AsyncCommand() {
            @Override
            public void execute(Context ctx, CommandChain chain) {
                LOGGER.atLevel(level).log("Executing command: {}", name);
                CommandChain loggingChain = new CommandChain() {
                    @Override
                    public void next() {
                        LOGGER.atLevel(level).log("Completed command: {}", name);
                        chain.next();
                    }

                    @Override
                    public void fail(Throwable e) {
                        LOGGER.atLevel(level).log("Failed command: {} ({})", name, e.toString());
                        chain.fail(e);
                    }

                    @Override
                    public void add(AsyncCommand command) {
                        chain.add(command);
                    }
                };
                runCatching(() -> cmd.execute(ctx, loggingChain), loggingChain::fail);
            }

            @Override
            public String toString() {
                return name;
            }
        };
    }

    /**
     * Creates and returns an asynchronous command wrapped with logging functionality.
     *
     * @param name the name used for identifying or labeling the logged command
     * @param cmd  the command to be executed and logged asynchronously
     * @return an asynchronous command with logging capabilities
     */
    public static AsyncCommand logged(String name, Command cmd) {
        return logged(name, async(cmd));
    }

    /**
     * Wraps the provided command with logging capabilities at the specified log level.
     *
     * @param name  the name to associate with the logged command
     * @param level the logging level to use
     * @param cmd   the command to be wrapped with logging functionality
     * @return an asynchronous command that includes logging behavior
     */
    public static AsyncCommand logged(String name, Level level, Command cmd) {
        return logged(name, level, async(cmd));
    }

    private static final ScheduledExecutorService TIMEOUT_SCHEDULER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "command-timeout-scheduler");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * Creates an {@link AsyncCommand} wrapper that executes the given command with a timeout.
     * If the wrapped command does not invoke {@link CommandChain#next()} or {@link CommandChain#fail(Throwable)}
     * within the specified timeout duration, the chain fails with a {@link CommandTimeoutException}.
     *
     * @param timeout the maximum duration to wait
     * @param unit    the time unit of the timeout duration
     * @param command the {@link AsyncCommand} to execute with timeout
     * @return an {@link AsyncCommand} that enforces the timeout
     */
    public static AsyncCommand withTimeout(long timeout, TimeUnit unit, AsyncCommand command) {
        return new AsyncCommand() {
            @Override
            public void execute(Context ctx, CommandChain chain) {
                AtomicBoolean completed = new AtomicBoolean(false);

                ScheduledFuture<?> timeoutFuture = TIMEOUT_SCHEDULER.schedule(() -> {
                    if (completed.compareAndSet(false, true)) {
                        chain.fail(new CommandTimeoutException("Command execution timed out after " + timeout + " " + unit.name().toLowerCase()));
                    }
                }, timeout, unit);

                CommandChain timeoutChain = new CommandChain() {
                    @Override
                    public void next() {
                        if (completed.compareAndSet(false, true)) {
                            timeoutFuture.cancel(false);
                            chain.next();
                        }
                    }

                    @Override
                    public void fail(Throwable e) {
                        if (completed.compareAndSet(false, true)) {
                            timeoutFuture.cancel(false);
                            chain.fail(e);
                        }
                    }

                    @Override
                    public void add(AsyncCommand cmd) {
                        chain.add(cmd);
                    }
                };

                runCatching(() -> command.execute(ctx, timeoutChain), timeoutChain::fail);
            }

            @Override
            public String toString() {
                return command.toString();
            }
        };
    }

    /**
     * Creates an {@link AsyncCommand} wrapper that executes the given synchronous command with a timeout.
     * If the command does not complete within the specified timeout duration, the chain fails
     * with a {@link CommandTimeoutException}.
     *
     * @param timeout the maximum duration to wait
     * @param unit    the time unit of the timeout duration
     * @param command the synchronous {@link Command} to execute with timeout
     * @return an {@link AsyncCommand} that enforces the timeout
     */
    public static AsyncCommand withTimeout(long timeout, TimeUnit unit, Command command) {
        return withTimeout(timeout, unit, async(command));
    }

    /**
     * Strips the {@link CompletionException} wrappers that {@code CompletableFuture} adds when an
     * exception crosses a dependent stage (e.g. {@code thenRun}), returning the original failure.
     * Failures must be propagated unwrapped, otherwise {@code doCatch} blocks match the wrapper
     * type instead of the real exception.
     *
     * @param t the throwable to unwrap
     * @return the innermost non-{@code CompletionException} cause, or {@code t} itself
     */
    static Throwable unwrap(Throwable t) {
        while (t instanceof CompletionException && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    /**
     * Code run by {@link #runCatching(Action, Consumer)}: it may throw anything.
     */
    @FunctionalInterface
    interface Action {
        @SuppressWarnings("squid:S00112")
        void run() throws Exception;
    }

    /**
     * Runs {@code action} and hands anything it throws, {@link Error}s included, to {@code onFailure}.
     * <p>
     * This is the single place where the library catches {@link Throwable}, and it does so on
     * purpose: a failure must always reach the chain (typically {@code onFailure} is
     * {@code chain::fail}). An {@code Error} that escaped would be lost in a pool thread and the
     * execution future would never complete.
     *
     * @param action    the code to run
     * @param onFailure receives whatever {@code action} throws
     */
    @SuppressWarnings("java:S1181")
    static void runCatching(Action action, Consumer<Throwable> onFailure) {
        try {
            action.run();
        } catch (Throwable t) {
            onFailure.accept(t);
        }
    }

    static AsyncCommand safe(AsyncCommand cmd) {
        return new AsyncCommand() {
            @Override
            public void execute(Context ctx, CommandChain chain) {
                runCatching(() -> cmd.execute(ctx, chain), chain::fail);
            }

            @Override
            public String toString() {
                // Keep the wrapped command's description in the executor's logs.
                return cmd.toString();
            }
        };
    }

}

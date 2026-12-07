package com.jaewa.commandchain;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CommandsTest {

    @Mock
    private Context context;

    @Mock
    private CommandChain chain;

    @Mock
    private Command mockCommand;

    @Mock
    private AsyncCommand mockAsyncCommand;

    @Mock
    private FailureHandler mockFailureHandler;

    @Test
    void testAsyncCommandAdapter() throws Exception {
        AsyncCommand async = Commands.async(mockCommand);
        async.execute(context, chain);
        
        verify(mockCommand).execute(context);
        verify(chain).next();
    }

    @Test
    void testAsyncCommandAdapterFailure() throws Exception {
        Exception ex = new RuntimeException("fail");
        doThrow(ex).when(mockCommand).execute(context);
        
        AsyncCommand async = Commands.async(mockCommand);
        async.execute(context, chain);
        
        verify(chain).fail(ex);
    }

    @Test
    void testAsyncFailureCommandAdapter() {
        Exception ex = new RuntimeException("original fail");
        AsyncFailureHandler async = Commands.async(mockFailureHandler);
        async.execute(ex, chain);
        
        verify(mockFailureHandler).execute(ex);
        verify(chain).next();
    }

    @Test
    void testAsyncFailureCommandAdapterFailure() {
        Exception ex = new RuntimeException("original fail");
        Exception exInHandler = new RuntimeException("handler fail");
        doThrow(exInHandler).when(mockFailureHandler).execute(ex);
        
        AsyncFailureHandler async = Commands.async(mockFailureHandler);
        async.execute(ex, chain);
        
        verify(chain).fail(exInHandler);
    }

    @Test
    void testWireTapCommand() {
        AtomicBoolean executed = new AtomicBoolean(false);
        Runnable runnable = () -> executed.set(true);

        AsyncCommand wireTap = Commands.wireTap(runnable);
        wireTap.execute(context, chain);

        await().atMost(1, TimeUnit.SECONDS).untilTrue(executed);
        verify(chain).next();
    }

    @Test
    void testSafeCommand() {
        RuntimeException ex = new RuntimeException("error");
        doThrow(ex).when(mockAsyncCommand).execute(any(), any());

        AsyncCommand safe = Commands.safe(mockAsyncCommand);
        safe.execute(context, chain);

        verify(chain).fail(ex);
    }

    @Test
    void testAsyncCompletableFutureSuccess() {
        CompletableFuture<String> future = new CompletableFuture<>();
        AsyncCommand async = Commands.async(future);
        async.execute(context, chain);

        future.complete("success");

        verify(chain).next();
    }

    @Test
    void testAsyncCompletableFutureFailure() {
        CompletableFuture<String> future = new CompletableFuture<>();
        AsyncCommand async = Commands.async(future);
        async.execute(context, chain);

        Exception ex = new RuntimeException("fail");
        future.completeExceptionally(ex);

        verify(chain).fail(any());
    }

    @Test
    void testAsyncRunnable() {
        AtomicBoolean run = new AtomicBoolean(false);
        Runnable runnable = () -> run.set(true);
        AsyncCommand async = Commands.async(runnable);
        async.execute(context, chain);

        assertTrue(run.get());
        verify(chain).next();
    }

    @Test
    void testOnEventQueueAsyncCommand() throws Exception {
        AsyncCommand onEvent = Commands.onEventQueue(mockAsyncCommand);

        // Test when not in EDT
        onEvent.execute(context, chain);
        await().atMost(1, TimeUnit.SECONDS).untilAsserted(() -> verify(mockAsyncCommand).execute(context, chain));

        // Test when in EDT
        SwingUtilities.invokeAndWait(() -> onEvent.execute(context, chain));
        verify(mockAsyncCommand, org.mockito.Mockito.atLeast(2)).execute(context, chain);
    }

    @Test
    void testOnEventQueueAsyncFailureHandler() throws Exception {
        AsyncFailureHandler mockAsyncHandler = mock(AsyncFailureHandler.class);
        AsyncFailureHandler onEvent = Commands.onEventQueue(mockAsyncHandler);
        Exception ex = new RuntimeException("fail");

        // Test when not in EDT
        onEvent.execute(ex, chain);
        await().atMost(1, TimeUnit.SECONDS).untilAsserted(() -> verify(mockAsyncHandler).execute(ex, chain));

        // Test when in EDT
        SwingUtilities.invokeAndWait(() -> onEvent.execute(ex, chain));
        verify(mockAsyncHandler, org.mockito.Mockito.atLeast(2)).execute(ex, chain);
    }

    @Test
    void testOnEventQueueFailureHandler() {
        FailureHandler handler = mock(FailureHandler.class);
        AsyncFailureHandler onEvent = Commands.onEventQueue(handler);
        Exception ex = new RuntimeException("fail");

        onEvent.execute(ex, chain);
        await().atMost(1, TimeUnit.SECONDS).untilAsserted(() -> verify(handler).execute(ex));
        verify(chain).next();
    }

    @Test
    void testOnEventQueueCommand() {
        Command cmd = mock(Command.class);
        AsyncCommand onEvent = Commands.onEventQueue(cmd);

        onEvent.execute(context, chain);
        await().atMost(1, TimeUnit.SECONDS).untilAsserted(() -> verify(cmd).execute(context));
        verify(chain).next();
    }

    @Test
    void testConditionalTrue() {
        AsyncCommand trueCommand = mock(AsyncCommand.class);
        AsyncCommand falseCommand = mock(AsyncCommand.class);
        
        AsyncCommand conditional = Commands.conditional(ctx -> true, trueCommand, falseCommand);
        conditional.execute(context, chain);
        
        verify(trueCommand).execute(context, chain);
        verify(falseCommand, never()).execute(any(), any());
    }

    @Test
    void testConditionalFalse() {
        AsyncCommand trueCommand = mock(AsyncCommand.class);
        AsyncCommand falseCommand = mock(AsyncCommand.class);
        
        AsyncCommand conditional = Commands.conditional(ctx -> false, trueCommand, falseCommand);
        conditional.execute(context, chain);
        
        verify(falseCommand).execute(context, chain);
        verify(trueCommand, never()).execute(any(), any());
    }

    @Test
    void testConditionalTwoArgsTrue() {
        AsyncCommand trueCommand = mock(AsyncCommand.class);

        AsyncCommand conditional = Commands.conditional(ctx -> true, trueCommand);
        conditional.execute(context, chain);

        verify(trueCommand).execute(context, chain);
    }

    @Test
    void testConditionalTwoArgsFalse() {
        AsyncCommand trueCommand = mock(AsyncCommand.class);

        AsyncCommand conditional = Commands.conditional(ctx -> false, trueCommand);
        conditional.execute(context, chain);

        verify(trueCommand, never()).execute(any(), any());
        verify(chain).next();
    }

    @Test
    void testConstructorIsPrivate() throws NoSuchMethodException, IllegalAccessException, InvocationTargetException, InstantiationException {
        Constructor<Commands> constructor = Commands.class.getDeclaredConstructor();
        assertTrue(java.lang.reflect.Modifier.isPrivate(constructor.getModifiers()));
        constructor.setAccessible(true);
        Commands instance = constructor.newInstance();
        assertNotNull(instance);
    }

    @Test
    void testWithTimeoutCallsNextBeforeTimeout() {
        doAnswer(invocation -> {
            CommandChain cc = invocation.getArgument(1);
            cc.next();
            return null;
        }).when(mockAsyncCommand).execute(any(), any());

        AsyncCommand timed = Commands.withTimeout(200, TimeUnit.MILLISECONDS, mockAsyncCommand);
        timed.execute(context, chain);

        verify(chain).next();
        verify(chain, never()).fail(any());
    }

    @Test
    void testWithTimeoutCallsFailBeforeTimeout() {
        Exception expectedEx = new RuntimeException("custom failure");
        doAnswer(invocation -> {
            CommandChain cc = invocation.getArgument(1);
            cc.fail(expectedEx);
            return null;
        }).when(mockAsyncCommand).execute(any(), any());

        AsyncCommand timed = Commands.withTimeout(200, TimeUnit.MILLISECONDS, mockAsyncCommand);
        timed.execute(context, chain);

        verify(chain).fail(expectedEx);
        verify(chain, never()).next();
    }

    @Test
    void testWithTimeoutExpiresAndCallsFailWithCommandTimeoutException() {
        AsyncCommand timed = Commands.withTimeout(50, TimeUnit.MILLISECONDS, mockAsyncCommand);
        timed.execute(context, chain);

        await().atMost(1, TimeUnit.SECONDS).untilAsserted(() ->
                verify(chain).fail(isA(CommandTimeoutException.class))
        );
        verify(chain, never()).next();
    }

    @Test
    void testWithTimeoutCommandCallsNextAfterTimeoutIsIgnored() {
        AtomicBoolean timeoutDone = new AtomicBoolean(false);
        AtomicBoolean commandDone = new AtomicBoolean(false);

        AsyncCommand hangingCommand = (ctx, cc) -> new Thread(() -> {
            await().atMost(1, TimeUnit.SECONDS).untilTrue(timeoutDone);
            cc.next();
            commandDone.set(true);
        }).start();

        AsyncCommand timed = Commands.withTimeout(50, TimeUnit.MILLISECONDS, hangingCommand);
        timed.execute(context, chain);

        await().atMost(1, TimeUnit.SECONDS).untilAsserted(() -> {
            verify(chain).fail(isA(CommandTimeoutException.class));
            timeoutDone.set(true);
        });

        await().atMost(1, TimeUnit.SECONDS).untilTrue(commandDone);
        verify(chain, never()).next();
    }

    @Test
    void testWithTimeoutCommandCallsFailAfterTimeoutIsIgnored() {
        AtomicBoolean timeoutDone = new AtomicBoolean(false);
        AtomicBoolean commandDone = new AtomicBoolean(false);
        Exception lateEx = new RuntimeException("late error");

        AsyncCommand hangingCommand = (ctx, cc) -> new Thread(() -> {
            await().atMost(1, TimeUnit.SECONDS).untilTrue(timeoutDone);
            cc.fail(lateEx);
            commandDone.set(true);
        }).start();

        AsyncCommand timed = Commands.withTimeout(50, TimeUnit.MILLISECONDS, hangingCommand);
        timed.execute(context, chain);

        await().atMost(1, TimeUnit.SECONDS).untilAsserted(() -> {
            verify(chain).fail(isA(CommandTimeoutException.class));
            timeoutDone.set(true);
        });

        await().atMost(1, TimeUnit.SECONDS).untilTrue(commandDone);
        verify(chain, never()).fail(lateEx);
    }

    @Test
    void testWithTimeoutCommandThrowsExceptionSynchronously() {
        RuntimeException ex = new RuntimeException("sync error");
        doThrow(ex).when(mockAsyncCommand).execute(any(), any());

        AsyncCommand timed = Commands.withTimeout(200, TimeUnit.MILLISECONDS, mockAsyncCommand);
        timed.execute(context, chain);

        verify(chain).fail(ex);
        verify(chain, never()).next();
    }

    @Test
    void testWithTimeoutDelegatesAdd() {
        doAnswer(invocation -> {
            CommandChain cc = invocation.getArgument(1);
            cc.add(mockAsyncCommand);
            cc.next();
            return null;
        }).when(mockAsyncCommand).execute(any(), any());

        AsyncCommand timed = Commands.withTimeout(200, TimeUnit.MILLISECONDS, mockAsyncCommand);
        timed.execute(context, chain);

        verify(chain).add(mockAsyncCommand);
        verify(chain).next();
    }

    @Test
    void testWithTimeoutTimeUnitOverload() {
        AsyncCommand timed = Commands.withTimeout(50, TimeUnit.MILLISECONDS, mockAsyncCommand);
        timed.execute(context, chain);

        await().atMost(1, TimeUnit.SECONDS).untilAsserted(() ->
                verify(chain).fail(isA(CommandTimeoutException.class))
        );
    }

    @Test
    void testWithTimeoutSynchronousCommandSuccess() throws Exception {
        AsyncCommand timed = Commands.withTimeout(200, TimeUnit.MILLISECONDS, mockCommand);
        timed.execute(context, chain);

        verify(mockCommand).execute(context);
        verify(chain).next();
    }

    @Test
    void testWithTimeoutSynchronousCommandFailure() throws Exception {
        Exception ex = new RuntimeException("sync cmd failure");
        doThrow(ex).when(mockCommand).execute(context);

        AsyncCommand timed = Commands.withTimeout(200, TimeUnit.MILLISECONDS, mockCommand);
        timed.execute(context, chain);

        verify(chain).fail(ex);
    }

    @Test
    void testWithTimeoutToString() {
        AsyncCommand timed = Commands.withTimeout(200, TimeUnit.MILLISECONDS, mockAsyncCommand);
        assertEquals(mockAsyncCommand.toString(), timed.toString());
    }

    // Regression: logged() reported the command as executed as soon as execute() returned,
    // which for an asynchronous command is before it completes.
    @Test
    void testLoggedCompletesOnlyWhenTheCommandDoes() {
        AtomicReference<CommandChain> innerChain = new AtomicReference<>();
        AsyncCommand logged = Commands.logged("Fetch", (ctx, c) -> innerChain.set(c));

        logged.execute(context, chain);
        verify(chain, never()).next();

        innerChain.get().next();
        verify(chain).next();
    }

    @Test
    void testLoggedPropagatesFailures() {
        RuntimeException failure = new RuntimeException("boom");
        Commands.logged("Fail", (ctx, c) -> c.fail(failure)).execute(context, chain);
        verify(chain).fail(failure);

        CommandChain otherChain = mock(CommandChain.class);
        Commands.logged("Throw", (AsyncCommand) (ctx, c) -> { throw failure; }).execute(context, otherChain);
        verify(otherChain).fail(failure);
    }

    @Test
    void testLoggedAndSafeExposeTheCommandName() {
        AsyncCommand logged = Commands.logged("Fetch", mockAsyncCommand);
        assertEquals("Fetch", logged.toString());
        assertEquals("Fetch", Commands.safe(logged).toString());
    }

    @Test
    void testWireTapWithExtractorPassesExtractedDataAsynchronously() {
        when(context.get("orderId", String.class)).thenReturn("12345");
        CountDownLatch consumerMayRun = new CountDownLatch(1);
        AtomicReference<String> consumed = new AtomicReference<>();

        AsyncCommand wireTap = Commands.wireTap(ctx -> ctx.get("orderId", String.class), id -> {
            try {
                consumerMayRun.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            consumed.set(id);
        });
        wireTap.execute(context, chain);

        // The chain does not wait for the consumer.
        verify(chain).next();
        assertNull(consumed.get());

        consumerMayRun.countDown();
        await().atMost(1, TimeUnit.SECONDS).until(() -> "12345".equals(consumed.get()));
    }

    @Test
    void testWireTapExtractsDataBeforeTheChainMovesOn() throws Exception {
        AtomicReference<Object> consumed = new AtomicReference<>();

        CommandExecutor executor = CommandExecutor.pipelineBuilder()
                .exec(ctx -> ctx.set("value", "first"))
                .exec(Commands.wireTap(ctx -> ctx.get("value", String.class), consumed::set))
                .exec(ctx -> ctx.set("value", "second"))
                .build();

        executor.start(new DefaultContext()).get(5, TimeUnit.SECONDS);

        await().atMost(1, TimeUnit.SECONDS).until(() -> consumed.get() != null);
        assertEquals("first", consumed.get());
    }

    @Test
    void testWireTapExtractorFailureFailsTheChain() {
        RuntimeException failure = new RuntimeException("extract");

        CommandExecutor executor = CommandExecutor.pipelineBuilder()
                .exec(Commands.wireTap(ctx -> { throw failure; }, value -> { }))
                .build();

        ExecutionException ee = assertThrows(ExecutionException.class,
                () -> executor.start(new DefaultContext()).get(5, TimeUnit.SECONDS));
        assertEquals(failure, ee.getCause());
    }

    @Test
    void testLoggedDelegatesAdd() {
        AsyncCommand added = mock(AsyncCommand.class);
        Commands.logged("Add", (ctx, c) -> c.add(added)).execute(context, chain);
        verify(chain).add(added);
    }

    @Test
    void testLoggedSynchronousCommandOverloads() throws Exception {
        Commands.logged("Sync", mockCommand).execute(context, chain);
        Commands.logged("SyncDebug", org.slf4j.event.Level.DEBUG, mockCommand).execute(context, chain);

        verify(mockCommand, times(2)).execute(context);
        verify(chain, times(2)).next();
    }

    @Test
    void testLoggedWithLevelDelegatesToTheCommand() {
        Commands.logged("Debug", org.slf4j.event.Level.DEBUG, mockAsyncCommand).execute(context, chain);
        verify(mockAsyncCommand).execute(eq(context), any(CommandChain.class));
    }

    @Test
    void testUnwrapStripsNestedCompletionExceptions() {
        IllegalStateException original = new IllegalStateException();

        assertSame(original, Commands.unwrap(new CompletionException(new CompletionException(original))));
        assertSame(original, Commands.unwrap(original));

        CompletionException withoutCause = new CompletionException("no cause", null);
        assertSame(withoutCause, Commands.unwrap(withoutCause));

        // Only CompletionException is a wrapper: other causes are part of the user's exception.
        RuntimeException withCause = new RuntimeException(original);
        assertSame(withCause, Commands.unwrap(withCause));
    }
}

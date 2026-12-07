package com.jaewa.commandchain;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;


@ExtendWith(MockitoExtension.class)
class CommandExecutorTest {

    private Context context;

    @Mock
    private AsyncCommand command1;

    @Mock
    private AsyncCommand command2;

    @Mock
    private AsyncCommand command3;

    @Mock
    private AsyncFailureHandler failureHandler;

    @BeforeEach
    void setUp() {
        context = new DefaultContext();
    }

    @Test
    void testExecutePipeline() throws Exception {

        doAnswer(invocation -> {
            ((CommandChain)invocation.getArgument(1)).next();
            return null;
        }).when(command1).execute(any(), any());
        doAnswer(invocation -> {
            ((CommandChain)invocation.getArgument(1)).next();
            return null;
        }).when(command2).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .exec(command2)
                .onFailure(failureHandler)
                .build();


        commandExecutor.start(context).get(5, TimeUnit.SECONDS);

        InOrder inOrder = inOrder(command1, command2, failureHandler);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(command2).execute(any(Context.class), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2, failureHandler);
    }

    @Test
    void testExecuteQueue() throws Exception {

        doAnswer(invocation -> {
            ((CommandChain)invocation.getArgument(1)).next();
            return null;
        }).when(command1).execute(any(), any());
        doAnswer(invocation -> {
            ((CommandChain)invocation.getArgument(1)).next();
            return null;
        }).when(command2).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.queueBuilder()
                .exec(command1)
                .exec(command2)
                .onFailure(failureHandler)
                .build();


        commandExecutor.start(context).get(5, TimeUnit.SECONDS);

        InOrder inOrder = inOrder(command1, command2, failureHandler);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(command2).execute(any(Context.class), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2, failureHandler);
    }

    @Test
    void testFailureWithoutHandler() {
        RuntimeException testException = new RuntimeException("Test error");

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).fail(testException);
            return null;
        }).when(command1).execute(any(Context.class), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .exec(command2)
                .build();

        ExecutionException ee = assertThrows(ExecutionException.class,
                () -> commandExecutor.start(context).get(5, TimeUnit.SECONDS));
        assertEquals(testException, ee.getCause());

        InOrder inOrder = inOrder(command1, command2);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2);
    }

    @Test
    void testFailureWithHandlerThatFails() {
        RuntimeException testException = new RuntimeException("Test error");
        RuntimeException handlerException = new RuntimeException("Handler error");

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).fail(testException);
            return null;
        }).when(command1).execute(any(), any());

        doAnswer(invocation -> {
            assertEquals(testException, invocation.getArgument(0));
            ((CommandChain) invocation.getArgument(1)).fail(handlerException);
            return null;
        }).when(failureHandler).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .exec(command2)
                .onFailure(failureHandler)
                .build();

        ExecutionException ee = assertThrows(ExecutionException.class,
                () -> commandExecutor.start(context).get(5, TimeUnit.SECONDS));
        assertEquals(handlerException, ee.getCause());

        InOrder inOrder = inOrder(command1, command2, failureHandler);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(failureHandler).execute(eq(testException), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2, failureHandler);
    }

    // Regression: an exception thrown by the failure handler used to be lost in the pool
    // thread, leaving the execution future incomplete forever.

    @Test
    void testFailureWithHandlerThatThrows() {
        RuntimeException testException = new RuntimeException("Test error");
        IllegalStateException handlerException = new IllegalStateException("Handler error");

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec((ctx, chain) -> chain.fail(testException))
                .onFailure((AsyncFailureHandler) (e, chain) -> {
                    throw handlerException;
                })
                .build();

        ExecutionException ee = assertThrows(ExecutionException.class,
                () -> commandExecutor.start(context).get(5, TimeUnit.SECONDS));
        assertEquals(handlerException, ee.getCause());
        assertArrayEquals(new Throwable[]{testException}, handlerException.getSuppressed());
    }

    @Test
    void testFailureWithHandlerThatRethrowsOriginalException() {
        RuntimeException testException = new RuntimeException("Test error");

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec((ctx, chain) -> chain.fail(testException))
                .onFailure((AsyncFailureHandler) (e, chain) -> {
                    throw (RuntimeException) e;
                })
                .build();

        ExecutionException ee = assertThrows(ExecutionException.class,
                () -> commandExecutor.start(context).get(5, TimeUnit.SECONDS));
        assertEquals(testException, ee.getCause());
        assertEquals(0, testException.getSuppressed().length);
    }

    @Test
    void testFailureWithEventQueueHandlerThatThrows() {
        IllegalStateException handlerException = new IllegalStateException("Handler error");

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec((ctx, chain) -> chain.fail(new RuntimeException("Test error")))
                .onFailure(Commands.onEventQueue((AsyncFailureHandler) (e, chain) -> {
                    throw handlerException;
                }))
                .build();

        ExecutionException ee = assertThrows(ExecutionException.class,
                () -> commandExecutor.start(context).get(5, TimeUnit.SECONDS));
        assertEquals(handlerException, ee.getCause());
    }

    @Test
    void testEventQueueCommandThatThrows() {
        IllegalStateException commandException = new IllegalStateException("Command error");

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(Commands.onEventQueue((AsyncCommand) (ctx, chain) -> {
                    throw commandException;
                }))
                .build();

        ExecutionException ee = assertThrows(ExecutionException.class,
                () -> commandExecutor.start(context).get(5, TimeUnit.SECONDS));
        assertEquals(commandException, ee.getCause());
    }

    // Regression: an Error (not an Exception) thrown by a command or handler escaped the
    // catch blocks, so the chain was never notified and the execution future hung forever.

    @Test
    void testCommandThatThrowsError() {
        AssertionError error = new AssertionError("Command error");

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec((Command) ctx -> {
                    throw error;
                })
                .build();

        assertFailsWith(error, commandExecutor);
    }

    @Test
    void testAsyncCommandThatThrowsError() {
        AssertionError error = new AssertionError("Command error");

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec((AsyncCommand) (ctx, chain) -> {
                    throw error;
                })
                .build();

        assertFailsWith(error, commandExecutor);
    }

    @Test
    void testTimedCommandThatThrowsError() {
        AssertionError error = new AssertionError("Command error");

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(Commands.withTimeout(5, TimeUnit.SECONDS, (AsyncCommand) (ctx, chain) -> {
                    throw error;
                }))
                .build();

        assertFailsWith(error, commandExecutor);
    }

    @Test
    void testEventQueueCommandThatThrowsError() {
        AssertionError error = new AssertionError("Command error");

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(Commands.onEventQueue((AsyncCommand) (ctx, chain) -> {
                    throw error;
                }))
                .build();

        assertFailsWith(error, commandExecutor);
    }

    @Test
    void testFailureHandlerThatThrowsError() {
        AssertionError error = new AssertionError("Handler error");

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec((ctx, chain) -> chain.fail(new RuntimeException("Test error")))
                .onFailure((FailureHandler) e -> {
                    throw error;
                })
                .build();

        assertFailsWith(error, commandExecutor);
    }

    @Test
    void testAsyncFailureHandlerThatThrowsError() {
        AssertionError error = new AssertionError("Handler error");

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec((ctx, chain) -> chain.fail(new RuntimeException("Test error")))
                .onFailure((AsyncFailureHandler) (e, chain) -> {
                    throw error;
                })
                .build();

        assertFailsWith(error, commandExecutor);
    }

    private void assertFailsWith(Throwable expected, CommandExecutor commandExecutor) {
        ExecutionException ee = assertThrows(ExecutionException.class,
                () -> commandExecutor.start(context).get(5, TimeUnit.SECONDS));
        assertEquals(expected, ee.getCause());
    }

    @Test
    void testFailureWithHandlerThatRecovers() throws Exception {
        RuntimeException testException = new RuntimeException("Test error");

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).fail(testException);
            return null;
        }).when(command1).execute(any(), any());

        doAnswer(invocation -> {
            assertEquals(testException, invocation.getArgument(0));
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(failureHandler).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command2).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .exec(command2)
                .onFailure(failureHandler)
                .build();

        commandExecutor.start(context).get(5, TimeUnit.SECONDS);

        InOrder inOrder = inOrder(command1, command2, failureHandler);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(failureHandler).execute(eq(testException), any(CommandChain.class));
        inOrder.verify(command2).execute(any(Context.class), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2, failureHandler);
    }

    @Test
    void testFailureWithHandlerThatRecoversButLaterCommandFails() throws Exception {
        RuntimeException firstException = new RuntimeException("First error");
        RuntimeException secondException = new RuntimeException("Second error");

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).fail(firstException);
            return null;
        }).when(command1).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command2).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).fail(secondException);
            return null;
        }).when(command3).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(failureHandler).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .exec(command2)
                .exec(command3)
                .onFailure(failureHandler)
                .build();

        commandExecutor.start(context).get(5, TimeUnit.SECONDS);

        InOrder inOrder = inOrder(command1, command2, command3, failureHandler);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(failureHandler).execute(eq(firstException), any(CommandChain.class));
        inOrder.verify(command2).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(command3).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(failureHandler).execute(eq(secondException), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2, command3, failureHandler);
    }


    @Test
    void testInterrupt() {

        doAnswer(invocation -> {
            ((Context)invocation.getArgument(0)).interrupt();
            ((CommandChain)invocation.getArgument(1)).next();
            return null;
        }).when(command1).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .exec(command2)
                .onFailure(failureHandler)
                .build();

        assertThrows(ExecutionException.class, () -> commandExecutor.start(context).get(5, TimeUnit.SECONDS));

        InOrder inOrder = inOrder(command1, command2, failureHandler);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2, failureHandler);
    }

    @Test
    void testInterruptWithFailureHandlerNotInvoked() {
        doAnswer(invocation -> {
            Context ctx = invocation.getArgument(0);
            ctx.interrupt();
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command1).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .exec(command2)
                .onFailure(failureHandler)
                .build();

        assertThrows(ExecutionException.class, () -> commandExecutor.start(context).get(5, TimeUnit.SECONDS));

        InOrder inOrder = inOrder(command1, command2, failureHandler);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2, failureHandler);
    }

    @Test
    void testInterruptCommandExecutor() {
        CommandExecutor executor = new CommandExecutor();

        // Test interrupt with null context
        executor.interrupt(); // Should not throw exception

        executor.start(context);

        executor.interrupt();
        assertTrue(executor.getCurrentContext().isInterrupted());
        assertFalse(context.isInterrupted());
    }

    // Regression: interrupt() propagated into the caller's context, which then stayed
    // interrupted forever and made every later execution with it fail immediately.
    @Test
    void testContextIsReusableAfterInterrupt() throws Exception {
        CompletableFuture<Void> release = new CompletableFuture<>();
        CommandExecutor executor = CommandExecutor.pipelineBuilder()
                .exec(Commands.async(release))
                .exec((ctx, chain) -> chain.next())
                .build();

        CompletableFuture<Void> first = executor.start(context);
        executor.interrupt();
        release.complete(null);
        ExecutionException ee = assertThrows(ExecutionException.class, () -> first.get(5, TimeUnit.SECONDS));
        assertInstanceOf(CommandInterruptedException.class, ee.getCause());

        assertFalse(context.isInterrupted());
        executor.start(context).get(5, TimeUnit.SECONDS);
    }

    @Test
    void testInterruptFromNestedBlockStopsTheWholeChain() {
        AtomicBoolean afterBlock = new AtomicBoolean();
        CommandExecutor executor = CommandExecutor.pipelineBuilder()
                .loop(new ForLoop<Integer>("i", () -> 0, i -> i < 1, i -> i + 1))
                    .exec(Context::interrupt)
                .end()
                .exec(ctx -> afterBlock.set(true))
                .build();

        assertThrows(ExecutionException.class, () -> executor.start(context).get(5, TimeUnit.SECONDS));
        assertFalse(afterBlock.get());
        assertFalse(context.isInterrupted());
    }

    @Test
    void testTimeoutWhenNextNotCalled() {
        doAnswer(invocation -> null).when(command1).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .build();

        assertThrows(TimeoutException.class, () -> commandExecutor.start(context).get(1, TimeUnit.SECONDS));
    }

    @Test
    void testTimeoutWhenNextNotCalledInFailureHandler() {
        // Il comando fallisce
        doAnswer(invocation -> {
            ((CommandChain)invocation.getArgument(1)).fail(new RuntimeException("Error"));
            return null;
        }).when(command1).execute(any(), any());

        // Il failureHandler non chiama né next() né fail()
        doAnswer(invocation -> null).when(failureHandler).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .onFailure(failureHandler)
                .build();

        assertThrows(TimeoutException.class, () -> commandExecutor.start(context).get(1, TimeUnit.SECONDS));
    }

    @Test
    void testExecuteWithDynamicAddition() throws Exception {
        doAnswer(invocation -> {
            CommandChain chain = invocation.getArgument(1);
            chain.add(command3);
            chain.next();
            return null;
        }).when(command1).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command2).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command3).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .exec(command2)
                .build();

        commandExecutor.start(context).get(5, TimeUnit.SECONDS);

        InOrder inOrder = inOrder(command1, command2, command3);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(command2).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(command3).execute(any(Context.class), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2, command3);
    }

    @Test
    void testStartContinuous() throws ExecutionException, InterruptedException, TimeoutException {
        doAnswer(invocation -> {
            CommandChain chain = invocation.getArgument(1);
            chain.next();
            return null;
        }).when(command1).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command2).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command3).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .exec(command2)
                .build();

        Future<Void> future = commandExecutor.startContinuous(context);
        future.get(5, TimeUnit.SECONDS);

        commandExecutor.add(command3);
        future.get(5, TimeUnit.SECONDS);

        InOrder inOrder = inOrder(command1, command2, command3);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(command2).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(command3).execute(any(Context.class), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2, command3);

    }

    @Test
    void testStartContinuousEmpty() throws ExecutionException, InterruptedException, TimeoutException {
        doAnswer(invocation -> {
            CommandChain chain = invocation.getArgument(1);
            chain.next();
            return null;
        }).when(command1).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command2).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command3).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder().build();
        Future<Void> future = commandExecutor.startContinuous(context);
        future.get(5, TimeUnit.SECONDS);

        commandExecutor.add(command1);
        commandExecutor.add(command2);
        future.get(5, TimeUnit.SECONDS);

        commandExecutor.add(command3);
        future.get(5, TimeUnit.SECONDS);

        InOrder inOrder = inOrder(command1, command2, command3);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(command2).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(command3).execute(any(Context.class), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2, command3);

    }

    @Test
    void testPipelineBuilderReexecution() throws Exception {

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command1).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command2).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                        .exec(command1)
                        .exec(command2)
                        .build();

        // First execution
        commandExecutor.start(context).get(5, TimeUnit.SECONDS);

        // Second execution
        commandExecutor.start(context).get(5, TimeUnit.SECONDS);

        InOrder inOrder = inOrder(command1, command2);
        // First execution
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(command2).execute(any(Context.class), any(CommandChain.class));
        // Second execution
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(command2).execute(any(Context.class), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2);
    }

    // Regression: starting an executor that was still running overwrote its execution state,
    // so the first execution's future never completed.
    @Test
    void testStartWhileRunningIsRejected() throws Exception {
        CompletableFuture<Void> release = new CompletableFuture<>();
        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(Commands.async(release))
                .build();

        CompletableFuture<Void> first = commandExecutor.start(context);

        assertThrows(IllegalStateException.class, () -> commandExecutor.start(context));
        assertThrows(IllegalStateException.class, () -> commandExecutor.startContinuous(context));

        release.complete(null);
        first.get(5, TimeUnit.SECONDS);

        // Once completed, the executor can be started again.
        commandExecutor.start(context).get(5, TimeUnit.SECONDS);
    }

    @Test
    void testNestedExecutorAlreadyRunningFailsTheChain() {
        CompletableFuture<Void> release = new CompletableFuture<>();
        CommandExecutor inner = CommandExecutor.pipelineBuilder()
                .exec(Commands.async(release))
                .build();
        inner.start(context);

        CommandExecutor outer = CommandExecutor.pipelineBuilder()
                .exec(inner)
                .build();

        ExecutionException ee = assertThrows(ExecutionException.class, () -> outer.start(context).get(5, TimeUnit.SECONDS));
        assertInstanceOf(IllegalStateException.class, ee.getCause());
        release.complete(null);
    }

    @Test
    void testQueueBuilderNoReexecution() throws Exception {

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command1).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command2).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.queueBuilder()
                        .exec(command1)
                        .exec(command2)
                        .build();

        // First execution
        commandExecutor.start(context).get(5, TimeUnit.SECONDS);

        // Second execution
        commandExecutor.start(context).get(5, TimeUnit.SECONDS);

        InOrder inOrder = inOrder(command1, command2);
        // Only first execution
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(command2).execute(any(Context.class), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2);
    }

    @Test
    void testConstructors() {
        CommandExecutor executor1 = new CommandExecutor();
        assertNotNull(executor1);
        
        CommandSource source = mock(CommandSource.class);
        CommandExecutor executor2 = new CommandExecutor(source);
        assertNotNull(executor2);
    }

    @Test
    void testStartWithNullContext() {
        CommandExecutor executor = new CommandExecutor();
        assertThrows(IllegalArgumentException.class, () -> executor.start(null));
    }

    @Test
    void testGetCurrentContext() {
        CommandExecutor executor = new CommandExecutor();
        assertNull(executor.getCurrentContext());
        
        executor.start(context);
        assertNotNull(executor.getCurrentContext());
    }

    @Test
    void testExecuteAsAsyncCommand() {
        CommandChain mockChain = mock(CommandChain.class);
        doAnswer(invocation -> {
            ((CommandChain)invocation.getArgument(1)).next();
            return null;
        }).when(command1).execute(any(), any());

        CommandExecutor executor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .build();
        
        executor.execute(context, mockChain);
        
        verify(mockChain, org.mockito.Mockito.timeout(1000)).next();
    }

    @Test
    void testNextCalledMultipleTimesBySameCommandIsIgnored() throws Exception {
        doAnswer(invocation -> {
            CommandChain chain = invocation.getArgument(1);
            chain.next();
            chain.next();
            return null;
        }).when(command1).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command2).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .exec(command2)
                .build();

        commandExecutor.start(context).get(5, TimeUnit.SECONDS);

        InOrder inOrder = inOrder(command1, command2);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(command2).execute(any(Context.class), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2);
    }

    @Test
    void testFailCalledAfterNextBySameCommandIsIgnored() throws Exception {
        doAnswer(invocation -> {
            CommandChain chain = invocation.getArgument(1);
            chain.next();
            chain.fail(new RuntimeException("Delayed or duplicate error"));
            return null;
        }).when(command1).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command2).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .exec(command2)
                .onFailure(failureHandler)
                .build();

        commandExecutor.start(context).get(5, TimeUnit.SECONDS);

        InOrder inOrder = inOrder(command1, command2, failureHandler);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(command2).execute(any(Context.class), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2, failureHandler);
    }

    @Test
    void testNextCalledAfterFailBySameCommandIsIgnored() {
        RuntimeException testException = new RuntimeException("Initial failure");

        doAnswer(invocation -> {
            CommandChain chain = invocation.getArgument(1);
            chain.fail(testException);
            chain.next();
            return null;
        }).when(command1).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .exec(command2)
                .build();

        ExecutionException ee = assertThrows(ExecutionException.class,
                () -> commandExecutor.start(context).get(5, TimeUnit.SECONDS));
        assertEquals(testException, ee.getCause());

        InOrder inOrder = inOrder(command1, command2);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2);
    }

    @Test
    void testFailCalledMultipleTimesBySameCommandIsIgnored() {
        RuntimeException firstException = new RuntimeException("First error");
        RuntimeException secondException = new RuntimeException("Second error");

        doAnswer(invocation -> {
            CommandChain chain = invocation.getArgument(1);
            chain.fail(firstException);
            chain.fail(secondException);
            return null;
        }).when(command1).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).fail(invocation.getArgument(0));
            return null;
        }).when(failureHandler).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .exec(command2)
                .onFailure(failureHandler)
                .build();

        ExecutionException ee = assertThrows(ExecutionException.class,
                () -> commandExecutor.start(context).get(5, TimeUnit.SECONDS));
        assertEquals(firstException, ee.getCause());

        InOrder inOrder = inOrder(command1, failureHandler, command2);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(failureHandler).execute(eq(firstException), any(CommandChain.class));

        verifyNoMoreInteractions(command1, failureHandler, command2);
    }

    @Test
    void testCallNextOrFailWhenNoLongerActiveCommandIsIgnored() throws Exception {
        AtomicReference<CommandChain> command1ChainRef = new AtomicReference<>();

        doAnswer(invocation -> {
            CommandChain chain = invocation.getArgument(1);
            command1ChainRef.set(chain);
            chain.next();
            return null;
        }).when(command1).execute(any(), any());

        doAnswer(invocation -> {
            // command1 tries to call next and fail while command2 is running
            command1ChainRef.get().next();
            command1ChainRef.get().fail(new RuntimeException("Late fail from command1"));

            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command2).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .exec(command2)
                .onFailure(failureHandler)
                .build();

        commandExecutor.start(context).get(5, TimeUnit.SECONDS);

        // Now pipeline is finished, calling next or fail on command1's chain should still be ignored
        command1ChainRef.get().next();
        command1ChainRef.get().fail(new RuntimeException("Late fail after finish"));

        InOrder inOrder = inOrder(command1, command2, failureHandler);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(command2).execute(any(Context.class), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2, failureHandler);
    }

    @Test
    void testFailureHandlerCallsNextMultipleTimesIsIgnored() throws Exception {
        RuntimeException testException = new RuntimeException("Test error");

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).fail(testException);
            return null;
        }).when(command1).execute(any(), any());

        doAnswer(invocation -> {
            CommandChain chain = invocation.getArgument(1);
            chain.next();
            chain.next();
            return null;
        }).when(failureHandler).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command2).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .exec(command2)
                .onFailure(failureHandler)
                .build();

        commandExecutor.start(context).get(5, TimeUnit.SECONDS);

        InOrder inOrder = inOrder(command1, failureHandler, command2);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(failureHandler).execute(eq(testException), any(CommandChain.class));
        inOrder.verify(command2).execute(any(Context.class), any(CommandChain.class));

        verifyNoMoreInteractions(command1, failureHandler, command2);
    }

    @Test
    void testFailureHandlerCallsFailMultipleTimesIsIgnored() {
        RuntimeException initialException = new RuntimeException("Initial error");
        RuntimeException handlerFirstException = new RuntimeException("Handler first error");
        RuntimeException handlerSecondException = new RuntimeException("Handler second error");

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).fail(initialException);
            return null;
        }).when(command1).execute(any(), any());

        doAnswer(invocation -> {
            CommandChain chain = invocation.getArgument(1);
            chain.fail(handlerFirstException);
            chain.fail(handlerSecondException);
            return null;
        }).when(failureHandler).execute(any(), any());

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .exec(command2)
                .onFailure(failureHandler)
                .build();

        ExecutionException ee = assertThrows(ExecutionException.class,
                () -> commandExecutor.start(context).get(5, TimeUnit.SECONDS));
        assertEquals(handlerFirstException, ee.getCause());

        InOrder inOrder = inOrder(command1, failureHandler, command2);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(failureHandler).execute(eq(initialException), any(CommandChain.class));

        verifyNoMoreInteractions(command1, failureHandler, command2);
    }

    @Test
    void testExecuteWithInnerCommandExecutorSuccess() throws Exception {
        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command1).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command2).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command3).execute(any(), any());

        CommandExecutor innerExecutor = CommandExecutor.pipelineBuilder()
                .exec(command2)
                .build();

        CommandExecutor mainExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .exec(innerExecutor)
                .exec(command3)
                .build();

        mainExecutor.start(context).get(5, TimeUnit.SECONDS);

        InOrder inOrder = inOrder(command1, command2, command3);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(command2).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(command3).execute(any(Context.class), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2, command3);
    }

    @Test
    void testExecuteWithInnerCommandExecutorFailure() throws Exception {
        RuntimeException innerException = new RuntimeException("Inner error");

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command1).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).fail(innerException);
            return null;
        }).when(command2).execute(any(), any());

        doAnswer(invocation -> {
            assertEquals(innerException, invocation.getArgument(0));
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(failureHandler).execute(any(), any());

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command3).execute(any(), any());

        CommandExecutor innerExecutor = CommandExecutor.pipelineBuilder()
                .exec(command2)
                .build();

        CommandExecutor mainExecutor = CommandExecutor.pipelineBuilder()
                .exec(command1)
                .exec(innerExecutor)
                .exec(command3)
                .onFailure(failureHandler)
                .build();

        mainExecutor.start(context).get(5, TimeUnit.SECONDS);

        InOrder inOrder = inOrder(command1, command2, failureHandler, command3);
        inOrder.verify(command1).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(command2).execute(any(Context.class), any(CommandChain.class));
        inOrder.verify(failureHandler).execute(eq(innerException), any(CommandChain.class));
        inOrder.verify(command3).execute(any(Context.class), any(CommandChain.class));

        verifyNoMoreInteractions(command1, command2, failureHandler, command3);
    }

    @Test
    void testAddFromAChainThatIsNoLongerActiveIsIgnored() throws Exception {
        AtomicReference<CommandChain> command1Chain = new AtomicReference<>();
        AsyncCommand late = mock(AsyncCommand.class);

        CommandExecutor commandExecutor = CommandExecutor.pipelineBuilder()
                .exec((ctx, chain) -> {
                    command1Chain.set(chain);
                    chain.next();
                })
                .build();

        commandExecutor.start(context).get(5, TimeUnit.SECONDS);
        command1Chain.get().add(late);

        // A second run must not execute the command added through the stale chain.
        commandExecutor.start(context).get(5, TimeUnit.SECONDS);
        verifyNoMoreInteractions(late);
    }

    @Test
    void testAddFromTheActiveChainRunsTheCommand() throws Exception {
        AtomicBoolean addedRan = new AtomicBoolean();

        CommandExecutor commandExecutor = CommandExecutor.queueBuilder()
                .exec((ctx, chain) -> {
                    chain.add(Commands.async((Command) c -> addedRan.set(true)));
                    chain.next();
                })
                .build();

        commandExecutor.start(context).get(5, TimeUnit.SECONDS);
        assertTrue(addedRan.get());
    }

    @Test
    void testContinuousFutureDelegatesToTheCurrentExecution() throws Exception {
        CompletableFuture<Void> release = new CompletableFuture<>();
        CommandExecutor commandExecutor = CommandExecutor.queueBuilder()
                .exec(Commands.async(release))
                .build();

        Future<Void> status = commandExecutor.startContinuous(context);
        assertFalse(status.isDone());
        assertFalse(status.isCancelled());

        release.complete(null);
        assertNull(status.get());
        assertTrue(status.isDone());

        commandExecutor.add((ctx, chain) -> { });
        assertFalse(status.isDone());
        assertTrue(status.cancel(true));
        assertTrue(status.isCancelled());
    }
}

package com.jaewa.commandchain;

import com.jaewa.commandchain.builders.MainExecutorBuilder;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class ForLoopTest {

    @Mock
    private AsyncCommand innerCommand;

    @Test
    void testForLoop() throws Exception {
        MainExecutorBuilder builder = CommandExecutor.pipelineBuilder();
        AtomicInteger counter = new AtomicInteger(0);
        
        ForLoop<Integer> forLoop = new ForLoop<>(
                "counter",
                () -> 0,
                val -> val < 3,
                val -> val + 1
        );

        doAnswer(invocation -> {
            Context ctx = invocation.getArgument(0);
            CommandChain chain = invocation.getArgument(1);
            
            ForLoop<?> loop = ctx.get("counter", ForLoop.class);
            assertEquals(counter.getAndIncrement(), loop.getValue());

            chain.next();
            return null;
        }).when(innerCommand).execute(any(), any());

        CommandExecutor executor = builder
                .loop(forLoop)
                    .exec(innerCommand)
                .end()
                .build();

        Context context = new DefaultContext();
        executor.start(context).get(5, TimeUnit.SECONDS);

        verify(innerCommand, times(3)).execute(any(Context.class), any());
        
        InOrder inOrder = inOrder(innerCommand);
        inOrder.verify(innerCommand, times(3)).execute(any(Context.class), any());
        
        assertEquals(3, forLoop.getValue());
    }

    @Test
    void testForLoopWithInnerFor() throws Exception {
        MainExecutorBuilder builder = CommandExecutor.pipelineBuilder();

        ForLoop<Integer> outerLoop = new ForLoop<>(
                "counter",
                () -> 0,
                val -> val < 3,
                val -> val + 1
        );
        ForLoop<Integer> innterLoop = new ForLoop<>(
                "counter",
                () -> 0,
                val -> val < 2,
                val -> val + 1
        );

        doAnswer(invocation -> {
            CommandChain chain = invocation.getArgument(1);
            chain.next();
            return null;
        }).when(innerCommand).execute(any(), any());

        CommandExecutor executor = builder
                .loop(outerLoop)
                    .loop(innterLoop)
                        .exec(innerCommand)
                    .end()
                .end()
                .build();

        Context context = new DefaultContext();
        executor.start(context).get(5, TimeUnit.SECONDS);

        verify(innerCommand, times(6)).execute(any(Context.class), any());

    }

    // Regression: an empty body completes synchronously, and chaining the next iteration
    // with thenRun recursed once per iteration until StackOverflowError.
    @Test
    void testForLoopWithEmptyBodyAndManyIterations() throws Exception {
        ForLoop<Integer> forLoop = new ForLoop<>("i", () -> 0, i -> i < 200_000, i -> i + 1);

        CommandExecutor executor = CommandExecutor.pipelineBuilder()
                .loop(forLoop)
                .end()
                .build();

        executor.start(new DefaultContext()).get(10, TimeUnit.SECONDS);

        assertEquals(200_000, forLoop.getValue());
    }

    @Test
    void testManualLoopWithoutVariableName() throws Exception {
        AtomicInteger iterations = new AtomicInteger();
        ForLoop<Integer> loop = new ForLoop<>(null, () -> 0, i -> i < 3, i -> i + 1);
        loop.add(Commands.async((Command) ctx -> iterations.incrementAndGet()));

        Context context = mock(Context.class);
        CommandExecutor executor = new CommandExecutor();
        executor.add(loop);
        executor.start(context).get(5, TimeUnit.SECONDS);

        assertEquals(3, iterations.get());
        verify(context, never()).set(any(), any());
    }

    @Test
    void testLoopFailsWhenTheContextIsAlreadyInterrupted() {
        ForLoop<Integer> loop = new ForLoop<>("i", () -> 0, i -> i < 3, i -> i + 1);
        DefaultContext context = new DefaultContext();
        context.interrupt();
        CommandChain chain = mock(CommandChain.class);

        loop.execute(context, chain);

        verify(chain, timeout(5_000)).fail(isA(CommandInterruptedException.class));
        verify(chain, never()).next();
    }

    @Test
    void testLoopBodyFailureStopsTheLoop() {
        AtomicInteger iterations = new AtomicInteger();
        IllegalStateException failure = new IllegalStateException();
        CommandExecutor executor = CommandExecutor.pipelineBuilder()
                .loop(new ForLoop<Integer>("i", () -> 0, i -> i < 5, i -> i + 1))
                    .exec(ctx -> {
                        if (iterations.incrementAndGet() == 2) {
                            throw failure;
                        }
                    })
                .end()
                .build();

        ExecutionException ee = assertThrows(ExecutionException.class,
                () -> executor.start(new DefaultContext()).get(5, TimeUnit.SECONDS));
        assertSame(failure, ee.getCause());
        assertEquals(2, iterations.get());
    }
}

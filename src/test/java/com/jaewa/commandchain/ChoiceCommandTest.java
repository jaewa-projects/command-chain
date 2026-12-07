package com.jaewa.commandchain;

import com.jaewa.commandchain.builders.ChoiceBuilder;
import com.jaewa.commandchain.builders.MainExecutorBuilder;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class ChoiceCommandTest {
    @Mock
    private AsyncCommand command1;
    @Mock
    private AsyncCommand command2;
    @Mock
    private AsyncCommand command3;

    private final MainExecutorBuilder builder = CommandExecutor.pipelineBuilder();
    private Context context;

    @BeforeEach
    void setUp() {

        context = new DefaultContext();
    }

    @Test
    void testWhen() throws ExecutionException, InterruptedException, TimeoutException {

        //@formatter:off
        CommandExecutor executor = builder
                .choice()
                    .when(ctx -> true)
                        .exec(command1)
                    .end()
                    .when(ctx -> true)
                        .exec(command2)
                    .end()
                    .otherwise()
                        .exec(command3)
                    .end()
                .end()
                .build();
        //@formatter:on

        doAnswer(invocation -> {
            ((CommandChain)invocation.getArgument(1)).next();
            return null;
        }).when(command1).execute(any(), any());

        executor.start(context).get(5, TimeUnit.SECONDS);

        verify(command1, times(1)).execute(any(), any());
        verify(command2, never()).execute(any(), any());
        verify(command3, never()).execute(any(), any());
    }

    @Test
    void testWhenSecondOption() throws ExecutionException, InterruptedException, TimeoutException {

        //@formatter:off
        CommandExecutor executor = builder
                .choice()
                    .when(ctx -> false)
                        .exec(command1)
                    .end()
                    .when(ctx -> true)
                        .exec(command2)
                    .end()
                    .otherwise()
                        .exec(command3)
                    .end()
                .end()
                .build();
        //@formatter:on

        doAnswer(invocation -> {
            ((CommandChain)invocation.getArgument(1)).next();
            return null;
        }).when(command2).execute(any(), any());


        executor.start(context).get(5, TimeUnit.SECONDS);

        verify(command1, never()).execute(any(), any());
        verify(command2, times(1)).execute(any(), any());
        verify(command3, never()).execute(any(), any());
    }

       @Test
    void testOtherwise() throws ExecutionException, InterruptedException, TimeoutException {

        CommandExecutor executor = builder
                .choice()
                    .when(ctx -> false)
                        .exec(command1)
                    .end()
                    .when(ctx -> false)
                        .exec(command2)
                    .end()
                    .otherwise()
                        .exec(command3)
                    .end()
                .end()
                .build();

           doAnswer(invocation -> {
               ((CommandChain)invocation.getArgument(1)).next();
               return null;
           }).when(command3).execute(any(), any());

           executor.start(context).get(5, TimeUnit.SECONDS);

        verify(command1, never()).execute(any(), any());
        verify(command2, never()).execute(any(), any());
        verify(command3, times(1)).execute(any(), any());
    }

    @Test
    void testNoOptionsNoOtherwise() throws ExecutionException, InterruptedException, TimeoutException {

        CommandExecutor executor = builder
                .choice()
                    .when(ctx -> false)
                        .exec(command1)
                    .end()
                    .when(ctx -> false)
                        .exec(command2)
                    .end()
                .end()
                .build();

           executor.start(context).get(5, TimeUnit.SECONDS);

        verify(command1, never()).execute(any(), any());
        verify(command2, never()).execute(any(), any());
        verify(command3, never()).execute(any(), any());
    }

    // Regression: adding commands to a choice before any branch was defined threw a bare
    // NullPointerException.
    @Test
    void testAddingCommandsBeforeAnyBranchIsRejected() {
        ChoiceBuilder<MainExecutorBuilder> choice = builder.choice();
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> choice.exec(command1));
        assertTrue(ex.getMessage().contains("when()"));
    }

    // Regression: a when() after otherwise() was silently accepted, but could never be selected.
    @Test
    void testWhenAfterOtherwiseIsRejected() {
        ChoiceBuilder<MainExecutorBuilder> choice = builder.choice().otherwise().exec(command1).end();
        assertThrows(IllegalStateException.class, () -> choice.when(ctx -> true));
    }

    @Test
    void testSecondOtherwiseIsRejected() {
        ChoiceBuilder<MainExecutorBuilder> choice = builder.choice().otherwise().exec(command1).end();
        assertThrows(IllegalStateException.class, choice::otherwise);
    }

    @Test
    void testManualChoice() throws Exception {
        ChoiceCommand choice = new ChoiceCommand();
        choice.when(ctx -> ctx.get("flag", Boolean.class));
        choice.add(command1);
        choice.otherwise();
        choice.add(command2);

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command2).execute(any(), any());

        context.set("flag", false);
        CommandExecutor executor = new CommandExecutor();
        executor.add(choice);
        executor.start(context).get(5, TimeUnit.SECONDS);

        verify(command1, never()).execute(any(), any());
        verify(command2, times(1)).execute(any(), any());
    }

    @Test
    void testManualAddBeforeAnyBranchIsRejected() {
        ChoiceCommand choice = new ChoiceCommand();
        assertThrows(IllegalStateException.class, () -> choice.add(command1));
    }

    @Test
    void testNoMatchingBranchContinuesTheChain() throws Exception {
        //@formatter:off
        CommandExecutor executor = builder
                .choice()
                    .when(ctx -> false)
                        .exec(command1)
                    .end()
                .end()
                .exec(command2)
                .build();
        //@formatter:on

        doAnswer(invocation -> {
            ((CommandChain) invocation.getArgument(1)).next();
            return null;
        }).when(command2).execute(any(), any());

        executor.start(context).get(5, TimeUnit.SECONDS);

        verify(command1, never()).execute(any(), any());
        verify(command2, times(1)).execute(any(), any());
    }
}

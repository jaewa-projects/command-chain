package com.jaewa.commandchain.builders;

import com.jaewa.commandchain.CommandExecutor;
import com.jaewa.commandchain.DefaultContext;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;

class AbstractExecutorBuilderTest {

    @Test
    void testWireTapRunnable() throws Exception {
        AtomicBoolean tapped = new AtomicBoolean();

        CommandExecutor executor = CommandExecutor.pipelineBuilder()
                .wireTap(() -> tapped.set(true))
                .build();

        executor.start(new DefaultContext()).get(5, TimeUnit.SECONDS);
        await().atMost(1, TimeUnit.SECONDS).untilTrue(tapped);
    }

    @Test
    void testWireTapWithExtractor() throws Exception {
        AtomicReference<String> consumed = new AtomicReference<>();

        CommandExecutor executor = CommandExecutor.pipelineBuilder()
                .exec(ctx -> ctx.set("orderId", "12345"))
                .wireTap(ctx -> ctx.get("orderId", String.class), consumed::set)
                .build();

        executor.start(new DefaultContext()).get(5, TimeUnit.SECONDS);
        await().atMost(1, TimeUnit.SECONDS).until(() -> consumed.get() != null);
        assertEquals("12345", consumed.get());
    }

    @Test
    void testWireTapInsideNestedBlock() throws Exception {
        AtomicReference<Object> consumed = new AtomicReference<>();

        //@formatter:off
        CommandExecutor executor = CommandExecutor.pipelineBuilder()
                .choice()
                    .when(ctx -> true)
                        .exec(ctx -> ctx.set("value", 42))
                        .wireTap(ctx -> ctx.get("value", Integer.class), consumed::set)
                    .end()
                .end()
                .build();
        //@formatter:on

        executor.start(new DefaultContext()).get(5, TimeUnit.SECONDS);
        await().atMost(1, TimeUnit.SECONDS).until(() -> consumed.get() != null);
        assertEquals(42, consumed.get());
    }
}

package com.jaewa.commandchain;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DefaultContextTest {

    @Test
    void testSetAndGet() {
        DefaultContext context = new DefaultContext();
        context.set("key1", "value1");
        context.set("key2", 123);

        assertEquals("value1", context.get("key1", String.class));
        assertEquals(123, context.get("key2", Integer.class));
    }

    @Test
    void testGetNonExistent() {
        DefaultContext context = new DefaultContext();
        assertNull(context.get("nonExistent", String.class));
    }

    @Test
    void testChildCanReadFromParent() {
        DefaultContext parent = new DefaultContext();
        parent.set("parentKey", "parentValue");

        DefaultContext child = new DefaultContext(parent);
        
        assertEquals("parentValue", child.get("parentKey", String.class));
    }

    @Test
    void testParentCannotReadFromChild() {
        DefaultContext parent = new DefaultContext();
        DefaultContext child = new DefaultContext(parent);

        child.set("childKey", "childValue");

        assertNull(parent.get("childKey", String.class));
        assertEquals("childValue", child.get("childKey", String.class));
    }

    @Test
    void testChildShadowsParent() {
        DefaultContext parent = new DefaultContext();
        parent.set("sharedKey", "parentValue");

        DefaultContext child = new DefaultContext(parent);
        child.set("sharedKey", "childValue");

        assertEquals("childValue", child.get("sharedKey", String.class));
        assertEquals("parentValue", parent.get("sharedKey", String.class));
    }

    @Test
    void testInterruptPropagatesUpToTheRootExcluded() {
        DefaultContext root = new DefaultContext();
        DefaultContext scope = new DefaultContext(root);
        DefaultContext child = new DefaultContext(scope);

        assertFalse(scope.isInterrupted());
        assertFalse(child.isInterrupted());

        child.interrupt();

        assertTrue(child.isInterrupted());
        assertTrue(scope.isInterrupted());
        // The root context belongs to the caller and must not be modified.
        assertFalse(root.isInterrupted());
    }
    
    @Test
    void testInterruptFromParent() {
        DefaultContext parent = new DefaultContext();
        DefaultContext child = new DefaultContext(parent);

        parent.interrupt();

        assertTrue(parent.isInterrupted());
        assertTrue(child.isInterrupted());
    }

    @Test
    void testNullValueShadowsParent() {
        DefaultContext parent = new DefaultContext();
        parent.set("key", "parentValue");
        DefaultContext child = new DefaultContext(parent);

        child.set("key", null);

        assertNull(child.get("key", String.class));
        assertEquals("parentValue", parent.get("key", String.class));
    }

    // Regression: variables were kept in a plain HashMap, while commands and asynchronous
    // callbacks access the context from different threads.
    @Test
    void testConcurrentWrites() throws Exception {
        DefaultContext context = new DefaultContext();
        int threads = 8;
        int perThread = 5_000;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int id = t;
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        context.set(id + "-" + i, i);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        for (int t = 0; t < threads; t++) {
            for (int i = 0; i < perThread; i++) {
                assertEquals(i, context.get(t + "-" + i, Integer.class));
            }
        }
    }
}

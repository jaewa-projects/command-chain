package com.jaewa.commandchain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class CommandTimeoutExceptionTest {

    @Test
    void testConstructors() {
        RuntimeException cause = new RuntimeException("cause");

        CommandTimeoutException defaultMessage = new CommandTimeoutException();
        assertEquals("Command execution timed out", defaultMessage.getMessage());
        assertNull(defaultMessage.getCause());

        assertEquals("custom", new CommandTimeoutException("custom").getMessage());

        CommandTimeoutException withMessageAndCause = new CommandTimeoutException("custom", cause);
        assertEquals("custom", withMessageAndCause.getMessage());
        assertSame(cause, withMessageAndCause.getCause());

        assertSame(cause, new CommandTimeoutException(cause).getCause());
    }
}

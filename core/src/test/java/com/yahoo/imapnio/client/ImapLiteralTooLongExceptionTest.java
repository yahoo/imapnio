package com.yahoo.imapnio.client;

import org.testng.Assert;
import org.testng.annotations.Test;

/**
 * Unit test for {@link ImapLiteralTooLongException}.
 */
public class ImapLiteralTooLongExceptionTest {

    /**
     * Tests that the message reports the announced size and the limit.
     */
    @Test
    public void testMessage() {
        final ImapLiteralTooLongException e = new ImapLiteralTooLongException(5, 4);
        Assert.assertEquals(e.getMessage(), "literal length (5) exceeds the allowed maximum (4)", "Message mismatched.");
    }
}

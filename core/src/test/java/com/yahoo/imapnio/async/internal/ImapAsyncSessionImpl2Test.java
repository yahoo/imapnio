package com.yahoo.imapnio.async.internal;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.mockito.Mockito;
import org.slf4j.Logger;
import org.testng.Assert;
import org.testng.annotations.Test;

import com.yahoo.imapnio.async.client.ImapAsyncSession.DebugMode;
import com.yahoo.imapnio.async.client.ImapFuture;
import com.yahoo.imapnio.async.exception.ImapAsyncClientException;
import com.yahoo.imapnio.async.exception.ImapAsyncClientException.FailureType;
import com.yahoo.imapnio.async.request.CapaCommand;
import com.yahoo.imapnio.async.response.ImapAsyncResponse;
import com.yahoo.imapnio.client.ImapClientRespReader;
import com.yahoo.imapnio.client.ImapLiteralTooLongException;
import com.yahoo.imapnio.command.ImapClientRespDecoder;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.string.StringDecoder;

/**
 * More unit tests for {@link ImapAsyncSessionImpl}.
 */
public class ImapAsyncSessionImpl2Test {

    /** Timeout in milliseconds for making get on future. */
    private static final long FUTURE_GET_TIMEOUT_MILLIS = 5L;

    /**
     * Tests, through the inbound handlers of a session, that a response literal over the limit fails only the command it belongs to, even when
     * the rest of that command's responses arrive in the same read: the future is done with the failure when the tagged response arrives, the
     * session is not closed, and the next command succeeds.
     *
     * @throws ImapAsyncClientException will not throw
     * @throws TimeoutException will not throw
     * @throws InterruptedException will not throw
     * @throws ExecutionException will not throw
     */
    @Test
    public void testResponseLiteralTooLongFailsOnlyThatCommand()
            throws ImapAsyncClientException, InterruptedException, TimeoutException, ExecutionException {
        final EmbeddedChannel channel = new EmbeddedChannel(new ImapClientRespReader(Integer.MAX_VALUE, 4),
                new StringDecoder(StandardCharsets.US_ASCII), new ImapClientRespDecoder());
        final ImapAsyncSessionImpl aSession = new ImapAsyncSessionImpl(Clock.systemUTC(), channel, Mockito.mock(Logger.class),
                DebugMode.DEBUG_OFF, 1L, channel.pipeline(), "user");

        // no command is pending: the response is dropped and nothing fails
        channel.writeInbound(Unpooled.copiedBuffer("* 1 FETCH (BODY[] {5}\r\nhello)\r\n", StandardCharsets.US_ASCII));

        final ImapFuture<ImapAsyncResponse> future = aSession.execute(new CapaCommand());
        final String responses = "* 1 FETCH (BODY[] {5}\r\nhello)\r\n* CAPABILITY IMAP4rev1\r\na1 OK done\r\n";
        channel.writeInbound(Unpooled.copiedBuffer(responses, StandardCharsets.US_ASCII));

        final ExecutionException ex = Assert.expectThrows(ExecutionException.class,
                () -> future.get(FUTURE_GET_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));
        final ImapAsyncClientException cause = (ImapAsyncClientException) ex.getCause();
        Assert.assertEquals(cause.getFailureType(), FailureType.RESPONSE_LITERAL_TOO_LONG, "Failure type mismatched.");
        Assert.assertEquals(cause.getCause().getClass(), ImapLiteralTooLongException.class, "Cause mismatched.");
        Assert.assertTrue(channel.isOpen(), "The session should stay open.");

        final ImapFuture<ImapAsyncResponse> nextFuture = aSession.execute(new CapaCommand());
        channel.writeInbound(Unpooled.copiedBuffer("* CAPABILITY IMAP4rev1\r\na2 OK done\r\n", StandardCharsets.US_ASCII));
        final int lines = nextFuture.get(FUTURE_GET_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS).getResponseLines().size();
        channel.finishAndReleaseAll();
        Assert.assertEquals(lines, 2, "The next command should succeed with its own responses.");
    }
}

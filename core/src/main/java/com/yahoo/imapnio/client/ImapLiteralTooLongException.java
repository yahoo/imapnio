package com.yahoo.imapnio.client;

import io.netty.handler.codec.TooLongFrameException;

/**
 * Thrown by {@link ImapClientRespReader} when a response announces a literal larger than the maximum allowed. The response is dropped, and the
 * responses after it are still read.
 */
public class ImapLiteralTooLongException extends TooLongFrameException {

    /** Required. */
    private static final long serialVersionUID = 1L;

    /**
     * @param literalBytes size the literal announced
     * @param maxLiteralBytes largest literal allowed
     */
    public ImapLiteralTooLongException(final int literalBytes, final int maxLiteralBytes) {
        super("literal length (" + literalBytes + ") exceeds the allowed maximum (" + maxLiteralBytes + ")");
    }
}

package com.yahoo.imapnio.client;

import java.util.List;

import javax.annotation.Nonnull;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.TooLongFrameException;
import io.netty.util.ReferenceCountUtil;

/**
 * Reads server responses from the channel and frames each complete response, gluing every literal onto the response that carries it.
 *
 * <p>
 * A response ends with its line unless the line ends with a literal: "{" (or "~{" for a literal8, RFC 3516), one or more digits, "}" and CRLF,
 * where a string starts, after SP or "(". The literal's bytes follow, and then the rest of the response, which can end with another literal.
 * </p>
 *
 * <p>
 * Only an untagged data response is read as carrying literals: a line starting with "*" whose next word is not OK, NO, BAD, BYE or PREAUTH. In
 * RFC 3501 section 9 those are the responses with strings: FETCH, and LIST, LSUB and STATUS for the mailbox name. A tagged response, a
 * continuation request and an untagged status response end with free-form text, so a count in braces at their end, such as a folder name ending
 * in {n} echoed in the text of a NO response, is part of the line. The charset list of a BADCHARSET response code is the one string in status
 * text; a literal there is not read.
 * </p>
 *
 * <p>
 * A line is searched for its end with {@link ByteBuf#indexOf}, as a plain line decoder does. Only a line ending with "}" and CRLF is looked at
 * further: its start for the kind of response, its last bytes for the count.
 * </p>
 *
 * @author kaituo
 *
 */
public class ImapClientRespReader extends ByteToMessageDecoder {

    /** Default for the largest literal read, which covers a whole message at the limits mail providers set, 25 MB to 40 MB. */
    public static final int DEFAULT_MAX_LITERAL_BYTES = 40 * 1024 * 1024;

    /** The words that start a status response after "*", in lower case. */
    private static final String[] STATUS_WORDS = { "ok", "no", "bad", "bye", "preauth" };

    /** The bit that turns an upper-case ASCII letter into its lower case. */
    private static final int LOWER_CASE_BIT = 0x20;

    /** Number base for the literal count. */
    private static final int RADIX = 10;

    /** Extra length to accommodate CRLF. */
    private static final int EXTRA_PADDING_LEN = 16;

    /** Literal response remaining bytes size. */
    private int literalCount;

    /** Literal response buffer. */
    private ByteBuf literalBuf;

    /** Maximum length of a line, without its line terminator. */
    private final int maxLineLength;

    /** Bytes of the current line already scanned, counted from the reader index, so a line split across reads is not scanned again. */
    private int scanned;

    /** Whether the rest of a line that exceeded {@link #maxLineLength} is being skipped. */
    private boolean discarding;

    /** Whether the response being read is dropped, because one of its literals exceeded {@link #maxLiteralBytes}. */
    private boolean dropping;

    /**
     * Largest literal read. A literal's count is trusted up to this size: its buffer is allocated in full when the count is read, in one
     * allocation that is never regrown. A literal that announces more is reported as an {@link ImapLiteralTooLongException}, and its response
     * is dropped.
     */
    private final int maxLiteralBytes;

    /**
     * Constructor of IMAP client response reader, with {@link #DEFAULT_MAX_LITERAL_BYTES}.
     *
     * @param maxLineLength maximum response line length
     */
    public ImapClientRespReader(final int maxLineLength) {
        this(maxLineLength, DEFAULT_MAX_LITERAL_BYTES);
    }

    /**
     * Constructor of IMAP client response reader.
     *
     * @param maxLineLength maximum response line length
     * @param maxLiteralBytes largest literal read, which is also the most bytes allocated for a literal before they arrive
     */
    public ImapClientRespReader(final int maxLineLength, final int maxLiteralBytes) {
        this.maxLineLength = maxLineLength;
        this.maxLiteralBytes = maxLiteralBytes;
        literalCount = -1;
    }

    /**
     * Decode has 2 modes:
     *
     * (a) line mode : The client will return the decoded line if the response ends with it, that is, the line does not end with a literal.
     *
     * (b) literal mode : When a line of an untagged data response ends with a literal announcement, the client keeps buffering the bytes until
     * all literal data is read, and then continues reading the rest of the response.
     *
     * At most one frame is added per call; {@link ByteToMessageDecoder} calls again while input remains.
     *
     * @param ctx the {@link ChannelHandlerContext} which this decoder belongs to
     * @param inputBuf the {@link ByteBuf} from which to read data
     * @param out the list the complete response is added to, as a {@link ByteBuf}
     * @throws Exception on decode failure
     */
    @Override
    protected void decode(final ChannelHandlerContext ctx, final ByteBuf inputBuf, final List<Object> out) throws Exception {
        while (inputBuf.readableBytes() > 0) {

            if (literalCount <= 0) { // LINE mode - read until CRLF

                final ByteBuf lineBuf = readLine(inputBuf);

                if (lineBuf == null) { // no CRLF seen in this case, don't return existing buffer since it is not done
                    return;
                }
                if (dropping) { // the line belongs to a dropped response, which ends with it unless another literal follows
                    ReferenceCountUtil.release(lineBuf);
                    dropping = literalCount >= 0;
                    continue;
                }
                if (this.literalCount < 0) { // the line does not end with a literal, so the response is complete
                    out.add(getFinalResponse(lineBuf));
                    return;
                }
                if (literalCount > maxLiteralBytes) {
                    ReferenceCountUtil.release(lineBuf);
                    // reported without throwing, which would leave the input already received unread until the next read
                    ctx.fireExceptionCaught(literalTooLong());
                    continue;
                }

                // literals follows if reaching here: one allocation, or one growth for a later literal, that fits the line and the whole literal
                final long needed = (long) lineBuf.readableBytes() + literalCount + EXTRA_PADDING_LEN;
                if (literalBuf == null) {
                    literalBuf = Unpooled.buffer((int) Math.min(needed, Integer.MAX_VALUE));
                } else if (literalBuf.writableBytes() < needed) {
                    literalBuf.capacity((int) Math.min(literalBuf.writerIndex() + needed, literalBuf.maxCapacity()));
                }
                writeLiteralBufFromLineBuf(lineBuf); // add current line (ex: "* 1 FETCH (FLAGS (\Seen $NotJunk) BODY[] {4495}\r\n")
                // back to top of loop to enter literal mode block

            } else { // LITERAL mode - read till reaching the count or end of inputBuf
                final int avail = inputBuf.readableBytes(); // available bytes unread in inputBuf
                final int actual = (literalCount <= avail) ? literalCount : avail; // actual length to copy
                if (dropping) {
                    inputBuf.skipBytes(actual);
                } else {
                    literalBuf.writeBytes(inputBuf, actual);
                }
                literalCount -= actual;
            }
        }
    }

    /**
     * Drops the response being read, whose literal exceeded {@link #maxLiteralBytes}, and builds the exception that reports it. The literal's
     * bytes and the rest of the response are skipped as they arrive.
     *
     * @return the exception to report
     */
    private ImapLiteralTooLongException literalTooLong() {
        dropping = true;
        if (literalBuf != null) {
            literalBuf.release();
            literalBuf = null;
        }
        return new ImapLiteralTooLongException(literalCount, maxLiteralBytes);
    }

    /**
     * Writes the given lineBuf to literalBuf. When writing is finished, we need to release the given lineBuf since this lineBuf will not be given to
     * StringDecoder to release.
     *
     * @param lineBuf the line buffer obtained from {@link #readLine(ByteBuf)}
     */
    private void writeLiteralBufFromLineBuf(@Nonnull final ByteBuf lineBuf) {
        literalBuf.writeBytes(lineBuf);
        ReferenceCountUtil.release(lineBuf); // Decreases the reference count by {@link 1}
    }

    /**
     * Prepares final response and clear the holding buffer.
     *
     * @param lineBuf the current line obtained from input buffer
     * @return final response in ByteBuf
     */
    private ByteBuf getFinalResponse(@Nonnull final ByteBuf lineBuf) {
        if (literalBuf == null) { // literalBuf is empty
            return lineBuf;
        }
        writeLiteralBufFromLineBuf(lineBuf);
        final ByteBuf result = literalBuf;
        // reset existing
        literalBuf = null;
        literalCount = -1;
        return result;
    }

    /**
     * Searches the input for the end of the line, from where the last call stopped. Sets {@link #literalCount} to the count of the literal the
     * line ends with, or to -1 if the line ends the response.
     *
     * @param inputBuf the input, whose reader index is at the start of the line
     * @return the line with its line terminator, or null if the line has not ended yet
     * @throws TooLongFrameException if the line is longer than {@link #maxLineLength}
     */
    private ByteBuf readLine(@Nonnull final ByteBuf inputBuf) throws TooLongFrameException {
        if (discarding && !discardLine(inputBuf)) {
            return null;
        }
        final int start = inputBuf.readerIndex();
        final int end = inputBuf.writerIndex();
        final int lf = inputBuf.indexOf(start + scanned, end, (byte) '\n');
        if (lf >= 0) {
            return endLine(inputBuf, lf - start);
        }
        scanned = end - start;
        if (scanned > maxLineLength) {
            inputBuf.skipBytes(inputBuf.readableBytes());
            discarding = true;
            throw tooLong(scanned);
        }
        return null;
    }

    /**
     * Skips input up to and including the next LF, which ends a line that exceeded {@link #maxLineLength}.
     *
     * @param inputBuf the input
     * @return true if the line has ended, false if all the input was skipped without reaching its end
     */
    private boolean discardLine(@Nonnull final ByteBuf inputBuf) {
        final int lf = inputBuf.indexOf(inputBuf.readerIndex(), inputBuf.writerIndex(), (byte) '\n');
        if (lf < 0) {
            inputBuf.skipBytes(inputBuf.readableBytes());
            return false;
        }
        inputBuf.readerIndex(lf + 1);
        discarding = false;
        return true;
    }

    /**
     * Ends the line at its LF and reads it from the input.
     *
     * @param inputBuf the input, whose reader index is at the start of the line
     * @param lf offset of the LF in the line
     * @return the line with its line terminator
     * @throws TooLongFrameException if the line is longer than {@link #maxLineLength}
     */
    private ByteBuf endLine(@Nonnull final ByteBuf inputBuf, final int lf) throws TooLongFrameException {
        scanned = 0;
        final int start = inputBuf.readerIndex();
        // the last two bytes before the LF in one read: a CR, and before it the "}" that would close a literal count
        final int last = lf >= 2 ? inputBuf.getShort(start + lf - 2) : lf == 1 ? inputBuf.getByte(start) : 0;
        final boolean crlf = (byte) last == '\r';
        final boolean brace = (byte) (last >> Byte.SIZE) == '}';
        final int contentLen = crlf ? lf - 1 : lf;
        if (contentLen > maxLineLength) {
            inputBuf.skipBytes(lf + 1);
            throw tooLong(contentLen);
        }
        final boolean inData = crlf && brace && (literalBuf != null || dropping || startsDataResponse(inputBuf, start, start + contentLen));
        literalCount = inData ? literalAtEnd(inputBuf, start, start + contentLen) : -1;
        return inputBuf.readRetainedSlice(lf + 1);
    }

    /**
     * Reads the literal announcement the line ends with, if any: "{" or "~{" at the start of a token, that is, after SP or "(", then one or more
     * digits and "}". Called only when the line ends with "}".
     *
     * @param lineBuf buffer holding the line
     * @param start index where the line starts
     * @param contentEnd index after the last byte before the line terminator
     * @return the literal count, or -1 if the line does not end with a literal announcement or its count exceeds {@link Integer#MAX_VALUE}
     */
    private int literalAtEnd(@Nonnull final ByteBuf lineBuf, final int start, final int contentEnd) {
        final int close = contentEnd - 1;
        int open = close - 1;
        while (open >= start && isDigit(lineBuf.getByte(open))) {
            open--;
        }
        if (open == close - 1 || open < start || lineBuf.getByte(open) != '{') {
            return -1;
        }
        int before = open - 1;
        if (before >= start && lineBuf.getByte(before) == '~') {
            before--;
        }
        if (before < start || (lineBuf.getByte(before) != ' ' && lineBuf.getByte(before) != '(')) {
            return -1;
        }
        long count = 0;
        for (int i = open + 1; i < close; i++) {
            count = count * RADIX + (lineBuf.getByte(i) - '0');
            if (count > Integer.MAX_VALUE) {
                return -1;
            }
        }
        return (int) count;
    }

    /**
     * @param b the byte
     * @return true if the byte is an ASCII digit
     */
    private boolean isDigit(final byte b) {
        return b >= '0' && b <= '9';
    }

    /**
     * Drops the response being read, whose line exceeded {@link #maxLineLength}, and builds the exception that reports it.
     *
     * @param length the length of the line read so far
     * @return the exception to throw
     */
    private TooLongFrameException tooLong(final int length) {
        scanned = 0;
        literalCount = -1;
        dropping = false;
        if (literalBuf != null) {
            literalBuf.release();
            literalBuf = null;
        }
        return new TooLongFrameException("frame length (" + length + ") exceeds the allowed maximum (" + maxLineLength + ")");
    }

    /**
     * Tells whether the line starts an untagged data response: "*", SP and a word other than {@link #STATUS_WORDS}, in any case.
     *
     * @param lineBuf buffer holding the line
     * @param start index where the line starts
     * @param contentEnd index after the last byte before the line terminator
     * @return true if the line starts an untagged data response
     */
    private boolean startsDataResponse(@Nonnull final ByteBuf lineBuf, final int start, final int contentEnd) {
        if (contentEnd - start < 2 || lineBuf.getByte(start) != '*' || lineBuf.getByte(start + 1) != ' ') {
            return false;
        }
        final int from = start + 2;
        final int sp = lineBuf.indexOf(from, contentEnd, (byte) ' ');
        final int len = (sp < 0 ? contentEnd : sp) - from;
        for (final String word : STATUS_WORDS) {
            if (len == word.length() && matchesWord(lineBuf, from, word)) {
                return false;
            }
        }
        return true;
    }

    /**
     * @param lineBuf buffer holding the line
     * @param from index where the bytes to compare start
     * @param word the lower-case ASCII word to compare against
     * @return true if the bytes equal the word, ignoring ASCII case
     */
    private boolean matchesWord(@Nonnull final ByteBuf lineBuf, final int from, @Nonnull final String word) {
        for (int i = 0; i < word.length(); i++) {
            if ((lineBuf.getByte(from + i) | LOWER_CASE_BIT) != word.charAt(i)) {
                return false;
            }
        }
        return true;
    }
}

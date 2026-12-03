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
 * Each line is scanned forward along the response grammar (RFC 9051 sections 4 and 7, RFC 3501 sections 4 and 7). A response starts with a tag,
 * "*" or "+". Status responses (OK, NO, BAD, BYE, PREAUTH) and continuation requests continue with resp-text: an optional bracketed response code,
 * then free-form text. Neither carries a literal, except the charset list of a BADCHARSET code, which RFC 3501 defines as astrings; it is scanned
 * as tokens, with quoted strings skipped so that a quoted "]" does not close it. Every other response is scanned as tokens. A literal opens only
 * where a string token starts, after SP or "(": "{" (or "~{" for a literal8, RFC 3516), one or more digits, "}" and CRLF. Anything else, such as
 * a folder name ending in {n} echoed in the text of a NO response, is part of the line, and the response ends with that line.
 * </p>
 *
 * <p>
 * Once a line reaches free-form text, or the tokens of a data response outside a BADCHARSET code, nothing later on it can change the scan, and
 * only its last bytes can announce a literal. The rest of the line is then searched for its end with {@link ByteBuf#indexOf}, as a plain line
 * decoder does, and only those last bytes are checked.
 * </p>
 *
 * @author kaituo
 *
 */
public class ImapClientRespReader extends ByteToMessageDecoder {

    /**
     * Where the scan of a line stands in the response grammar.
     */
    private enum ScanState {
        /** Reading the tag, "*" or "+". */
        TAG,
        /** Reading the word after the tag, which tells a status response from a data response. */
        STATUS_WORD,
        /** At the start of resp-text: "[" opens a response code, anything else starts the text. */
        RESP_TEXT,
        /** Reading the atom that names a response code. */
        CODE_NAME,
        /** Between or inside the tokens of a data response or of a BADCHARSET code. */
        TOKENS,
        /** Inside a quoted string within a BADCHARSET code. */
        QUOTED,
        /** After a backslash inside a quoted string. */
        QUOTED_ESCAPE,
        /** In resp-text that cannot carry a literal: free-form text, or a response code other than BADCHARSET. Runs to the end of the line. */
        TEXT
    }

    /** Status words whose remainder is resp-text, in upper case. */
    private static final String[] STATUS_WORDS = { "OK", "NO", "BAD", "BYE", "PREAUTH" };

    /** The one response code whose arguments can carry a literal (RFC 3501 section 9). */
    private static final String BADCHARSET = "BADCHARSET";

    /** SP in each of 8 bytes. */
    private static final long SPACES = 0x2020202020202020L;

    /** LF in each of 8 bytes. */
    private static final long LINE_FEEDS = 0x0A0A0A0A0A0A0A0AL;

    /** The low 7 bits of each of 8 bytes. */
    private static final long LOW_BITS = 0x7F7F7F7F7F7F7F7FL;

    /** The bit that turns an upper-case ASCII letter into its lower case, in each of 8 bytes. */
    private static final long LOWER_CASE_BITS = 0x2020202020202020L;

    /** The status words short enough to end within the first 8 bytes of a line, in lower case, as the low bytes of a long: ok, no, bad, bye. */
    private static final long[] SHORT_STATUS_WORDS = { 0x6F6BL, 0x6E6FL, 0x626164L, 0x627965L };

    /** Number base for the literal count. */
    private static final int RADIX = 10;

    /**
     * Most bytes allocated for a literal before they arrive. A literal's count is trusted up to this size: its buffer is allocated in full when
     * the count is read, in one allocation that is never regrown. The size covers a whole message at the limits mail providers set, 25 MB to
     * 40 MB. A larger literal gets this much at first and as much again each time it is filled, so a count that is not backed by bytes cannot
     * overflow the capacity or claim more than this.
     */
    private static final int MAX_TRUSTED_LITERAL = 40 * 1024 * 1024;

    /** Extra length to accommodate CRLF. */
    private static final int EXTRA_PADDING_LEN = 16;

    /** Literal response remaining bytes size. */
    private int literalCount;

    /** Literal response buffer. */
    private ByteBuf literalBuf;

    /** Whether the scan is inside a BADCHARSET code, which a "]" closes; a line after a literal can continue inside one. */
    private boolean inCode;

    /** Maximum length of a line, without its line terminator. */
    private final int maxLineLength;

    /** Bytes of the current line already scanned, counted from the reader index, so a line split across reads is not scanned again. */
    private int scanned;

    /** Whether the rest of a line that exceeded {@link #maxLineLength} is being skipped. */
    private boolean discarding;

    /** Where the scan of the current line stands. */
    private ScanState state;

    /** Offset in the line where the word being read started. */
    private int wordStart;

    /** Whether the line starts with "+", which makes it a continuation request if a SP follows. */
    private boolean plusFirst;

    /**
     * Constructor of IMAP client response reader.
     *
     * @param maxLineLength maximum response line length
     */
    public ImapClientRespReader(final int maxLineLength) {
        this.maxLineLength = maxLineLength;
        literalCount = -1;
    }

    /**
     * Decode has 2 modes:
     *
     * (a) line mode : The client will return the decoded line if the response ends with it, that is, the line does not end with a literal.
     *
     * (b) literal mode : When a line ends with a literal announcement at a position where the grammar allows one, the client keeps buffering the
     * bytes until all literal data is read, and then continues reading the rest of the response.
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
                if (this.literalCount < 0) { // the line does not end with a literal, so the response is complete
                    out.add(getFinalResponse(lineBuf));
                    return;
                }

                // literals follows if reaching here
                if (literalBuf == null) {
                    literalBuf = Unpooled.buffer(lineBuf.readableBytes() + Math.min(literalCount, MAX_TRUSTED_LITERAL) + EXTRA_PADDING_LEN);
                }
                writeLiteralBufFromLineBuf(lineBuf); // add current line (ex: "* 1 FETCH (FLAGS (\Seen $NotJunk) BODY[] {4495}\r\n")
                // back to top of loop to enter literal mode block

            } else { // LITERAL mode - read till reaching the count or end of inputBuf
                final int avail = inputBuf.readableBytes(); // available bytes unread in inputBuf
                final int actual = (literalCount <= avail) ? literalCount : avail; // actual length to copy
                if (literalBuf.writableBytes() < actual) {
                    growLiteralBuf(actual);
                }
                literalBuf.writeBytes(inputBuf, actual);
                literalCount -= actual;
            }
        }
    }

    /**
     * Grows the response buffer for literal bytes that do not fit, which happens for a literal after the first in a response and for one larger
     * than {@link #MAX_TRUSTED_LITERAL}: to fit the rest of the literal, or {@link #MAX_TRUSTED_LITERAL} more bytes if the rest is larger.
     *
     * @param needed bytes about to be written
     */
    private void growLiteralBuf(final int needed) {
        final long held = literalBuf.writerIndex();
        final long target = Math.max(held + needed, held + Math.min(literalCount, MAX_TRUSTED_LITERAL) + EXTRA_PADDING_LEN);
        literalBuf.capacity((int) Math.min(target, literalBuf.maxCapacity()));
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
     * Scans the input forward from where the last call stopped, along the response grammar, until the line ends. Sets {@link #literalCount} to the
     * count of the literal the line ends with, or to -1 if the line ends the response.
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
        if (scanned == 0) {
            startLine(literalBuf != null);
        }
        int i = start + scanned;
        if (scanned == 0 && state == ScanState.TAG && end - start >= Long.BYTES) {
            i += firstWords(inputBuf.getLong(start));
        }
        while (i < end && !isSettled()) {
            // one checked read of the buffer for up to 8 bytes of the line, rather than one per byte
            final int n = end - i >= Long.BYTES ? Long.BYTES : 1;
            long bytes = n == Long.BYTES ? inputBuf.getLong(i) : (long) inputBuf.getByte(i) << (Long.SIZE - Byte.SIZE);
            int k = 0;
            while (k < n && !isSettled()) {
                final byte b = (byte) (bytes >>> (Long.SIZE - Byte.SIZE));
                if (b == '\n') {
                    return endLine(inputBuf, i + k - start);
                }
                step(inputBuf, start, i + k - start, b);
                bytes <<= Byte.SIZE;
                k++;
            }
            i += k;
        }
        if (i < end) {
            final int lf = inputBuf.indexOf(i, end, (byte) '\n');
            if (lf >= 0) {
                return endLine(inputBuf, lf - start);
            }
            i = end;
        }
        scanned = i - start;
        if (scanned > maxLineLength) {
            inputBuf.skipBytes(inputBuf.readableBytes());
            discarding = true;
            throw tooLong(scanned);
        }
        return null;
    }

    /**
     * Reads the tag and the word after it out of the first 8 bytes of a line, when both end within them, and moves the scan past them as
     * {@link #step} would, without stepping byte by byte. Most lines start this way, such as "* 12 FETCH" or "a1 OK".
     *
     * @param first the first 8 bytes of the line, its first byte the highest
     * @return the bytes read, through the SP after the word, or 0 if the line must be stepped: the two words do not both end within the 8 bytes,
     *         the line ends before they do, or it starts a continuation request
     */
    private int firstWords(final long first) {
        final long spaces = bytesEqualTo(first, SPACES);
        final int sp1 = Long.numberOfLeadingZeros(spaces) / Byte.SIZE;
        if (sp1 >= Long.BYTES - 1) {
            return 0;
        }
        final int sp2 = Long.numberOfLeadingZeros(spaces & (-1L >>> ((sp1 + 1) * Byte.SIZE))) / Byte.SIZE;
        final int lf = Long.numberOfLeadingZeros(bytesEqualTo(first, LINE_FEEDS)) / Byte.SIZE;
        if (sp2 == Long.BYTES || lf < sp2 || (sp1 == 1 && (byte) (first >>> (Long.SIZE - Byte.SIZE)) == '+')) {
            return 0;
        }
        final int len = sp2 - sp1 - 1;
        final long word = len == 0 ? 0 : ((first | LOWER_CASE_BITS) << ((sp1 + 1) * Byte.SIZE)) >>> (Long.SIZE - len * Byte.SIZE);
        state = isShortStatusWord(word) ? ScanState.RESP_TEXT : ScanState.TOKENS;
        return sp2 + 1;
    }

    /**
     * @param bytes 8 bytes
     * @param pattern the byte to look for, in each of 8 bytes
     * @return the high bit set in each of the 8 bytes that equals the pattern's byte, and no other bit
     */
    private long bytesEqualTo(final long bytes, final long pattern) {
        final long diff = bytes ^ pattern;
        return ~(((diff & LOW_BITS) + LOW_BITS) | diff | LOW_BITS);
    }

    /**
     * @param word the bytes of a word in lower case, as the low bytes of a long
     * @return true if the word is one of {@link #SHORT_STATUS_WORDS}
     */
    private boolean isShortStatusWord(final long word) {
        for (final long statusWord : SHORT_STATUS_WORDS) {
            if (word == statusWord) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return true if nothing later on the line can change the scan: it is in free-form text, or in tokens outside a BADCHARSET code
     */
    private boolean isSettled() {
        return state == ScanState.TEXT || (state == ScanState.TOKENS && !inCode);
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
        literalCount = (crlf && brace && state == ScanState.TOKENS) ? literalAtEnd(inputBuf, start, start + contentLen) : -1;
        return inputBuf.readRetainedSlice(lf + 1);
    }

    /**
     * Reads the literal announcement the line ends with, if any: "{" or "~{" at the start of a token, that is, after SP or "(", then one or more
     * digits and "}". Called only when the line ends with "}" in {@link ScanState#TOKENS}, which these bytes cannot leave, so they are all tokens.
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
        if (literalBuf != null) {
            literalBuf.release();
            literalBuf = null;
        }
        return new TooLongFrameException("frame length (" + length + ") exceeds the allowed maximum (" + maxLineLength + ")");
    }

    /**
     * Sets the scan up for the start of a line.
     *
     * @param continuing true if the line continues a response after a literal, false if it starts a response
     */
    private void startLine(final boolean continuing) {
        if (!continuing) {
            inCode = false;
        }
        state = continuing ? ScanState.TOKENS : ScanState.TAG;
        wordStart = 0;
        plusFirst = false;
    }

    /**
     * Moves the scan of the line over one byte, until the line is settled (see {@link #isSettled()}).
     *
     * @param lineBuf buffer holding the line
     * @param start index in the buffer where the line starts
     * @param pos offset of the byte in the line
     * @param b the byte
     */
    private void step(@Nonnull final ByteBuf lineBuf, final int start, final int pos, final byte b) {
        switch (state) {
        case TAG:
            if (b == ' ') {
                state = (pos == 1 && plusFirst) ? ScanState.RESP_TEXT : ScanState.STATUS_WORD;
                wordStart = pos + 1;
            } else if (pos == 0) {
                plusFirst = b == '+';
            }
            break;
        case STATUS_WORD:
            if (b == ' ') {
                state = isStatusWord(lineBuf, start + wordStart, start + pos) ? ScanState.RESP_TEXT : ScanState.TOKENS;
            }
            break;
        case RESP_TEXT:
            state = (b == '[') ? ScanState.CODE_NAME : ScanState.TEXT;
            wordStart = pos + 1;
            break;
        case CODE_NAME:
            if (pos == wordStart && b != 'B' && b != 'b') { // not BADCHARSET, so the rest of the line is text
                state = ScanState.TEXT;
            } else if (b == ' ') {
                inCode = matchesWord(lineBuf, start + wordStart, start + pos, BADCHARSET);
                state = inCode ? ScanState.TOKENS : ScanState.TEXT;
            } else if (b == ']') {
                state = ScanState.TEXT;
            }
            break;
        case TOKENS: // inside a BADCHARSET code; quotes cannot span a line end, so only a quoted "]" changes framing
            if (b == '"') {
                state = ScanState.QUOTED;
            } else if (b == ']') {
                inCode = false;
                state = ScanState.TEXT;
            }
            break;
        case QUOTED:
            if (b == '\\') {
                state = ScanState.QUOTED_ESCAPE;
            } else if (b == '"') {
                state = ScanState.TOKENS;
            }
            break;
        default: // QUOTED_ESCAPE; a settled line is never stepped
            state = ScanState.QUOTED;
            break;
        }
    }

    /**
     * Tells whether the bytes in the given range are a status word, ignoring ASCII case.
     *
     * @param lineBuf buffer for the line
     * @param from index where the word starts
     * @param to index after the word
     * @return true if the word is one of {@link #STATUS_WORDS}
     */
    private boolean isStatusWord(@Nonnull final ByteBuf lineBuf, final int from, final int to) {
        for (final String word : STATUS_WORDS) {
            if (matchesWord(lineBuf, from, to, word)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param lineBuf buffer for the line
     * @param from index where the bytes to compare start
     * @param to index after the bytes to compare
     * @param word the upper-case ASCII word to compare against
     * @return true if the bytes in the range equal the word, ignoring ASCII case
     */
    private boolean matchesWord(@Nonnull final ByteBuf lineBuf, final int from, final int to, @Nonnull final String word) {
        if (to - from != word.length()) {
            return false;
        }
        for (int i = 0; i < word.length(); i++) {
            if (Character.toUpperCase((char) lineBuf.getByte(from + i)) != word.charAt(i)) {
                return false;
            }
        }
        return true;
    }
}

package com.yahoo.imapnio.client;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.testng.Assert;
import org.testng.annotations.Test;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.TooLongFrameException;

/**
 * Unit test for {@link ImapClientRespReader}.
 *
 * @author kaituo
 *
 */
public class ImapClientRespReaderTest {

    /**
     * Tests parsing single line response.
     *
     * @throws Exception not for this test
     */
    @Test
    public void testDecodeLineResponse() throws Exception {
        final String response = "A1 OK LOGIN completed\r\n";
        final byte[] responseBytes = response.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf = Unpooled.copiedBuffer(responseBytes, 0, responseBytes.length);
        final ImapClientRespReader respReader = new ImapClientRespReader(Integer.MAX_VALUE);
        final ByteBuf resultBuf = decodeOne(respReader, inputBuf);
        Assert.assertEquals(inputBuf.readableBytes(), 0, "readable bytes should be exhausted since there is a line.");
        final String result = resultBuf.toString(StandardCharsets.US_ASCII);
        Assert.assertEquals(result, response);
    }

    /**
     * Tests parsing literal response.
     *
     * @throws Exception not for this test
     */
    @Test
    public void testDecodeLiteralResponse() throws Exception {
        final String literalResponse = "* 1 FETCH BODY[HEADER] {10}\r\n" + "he: ader\r\n" + "\r\n";
        final byte[] responseBytes = literalResponse.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf = Unpooled.copiedBuffer(responseBytes, 0, responseBytes.length);
        final ImapClientRespReader respReader = new ImapClientRespReader(Integer.MAX_VALUE);
        final ByteBuf resultBuf = decodeOne(respReader, inputBuf);
        Assert.assertEquals(inputBuf.readableBytes(), 0, "readable bytes should be exhausted.");
        final String result = resultBuf.toString(StandardCharsets.US_ASCII);
        Assert.assertEquals(result, literalResponse);
    }

    /**
     * Tests parsing multiple literal responses.
     *
     * @throws Exception not for this test
     */
    @Test
    public void testDecodeMultipleLiteralResponse() throws Exception {
        final String literalResponse = "* 1 FETCH BODY {15}\r\n" + "abc\r\n" + "defghijklm BODY[HEADER] {5}\r\n" + "h:j\r\n" + "\r\n";
        final byte[] responseBytes = literalResponse.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf = Unpooled.copiedBuffer(responseBytes, 0, responseBytes.length);
        final ImapClientRespReader respReader = new ImapClientRespReader(Integer.MAX_VALUE);
        final ByteBuf resultBuf = decodeOne(respReader, inputBuf);
        Assert.assertEquals(inputBuf.readableBytes(), 0, "readable bytes should be exhausted.");
        final String result = resultBuf.toString(StandardCharsets.US_ASCII);
        Assert.assertEquals(result, literalResponse, "Data mismatched.");
    }

    /**
     * Tests when all literals data is in one input inputBuf but the newline is second.
     *
     * @throws Exception not for this test
     */
    @Test
    public void testDecodeLiteralResponseEndingInNextBuffer() throws Exception {
        // first buffer has all the literals (aka 15 bytes)
        final String literalResponse1 = "* 1 FETCH (BODY[] {15}\r\n" + "abcdefghijklm\r\n";
        final byte[] responseBytes1 = literalResponse1.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf1 = Unpooled.copiedBuffer(responseBytes1, 0, responseBytes1.length);
        final ImapClientRespReader respReader = new ImapClientRespReader(Integer.MAX_VALUE);
        final ByteBuf resultBuf1 = decodeOne(respReader, inputBuf1);
        Assert.assertEquals(inputBuf1.readableBytes(), 0, "readable bytes should be exhausted.");
        Assert.assertNull(resultBuf1, "should not return the bytebuf");

        final String literalResponse2 = ")\r\n";
        final byte[] responseBytes2 = literalResponse2.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf2 = Unpooled.copiedBuffer(responseBytes2, 0, responseBytes2.length);
        final ByteBuf resultBuf2 = decodeOne(respReader, inputBuf2);
        Assert.assertEquals(inputBuf2.readableBytes(), 0, "readable bytes should be exhausted.");
        final String result2 = resultBuf2.toString(StandardCharsets.US_ASCII);
        Assert.assertEquals(result2, literalResponse1 + literalResponse2, "data mismatched.");
    }

    /**
     * Tests when literals data spans over 2 input buffers.
     *
     * @throws Exception not for this test
     */
    @Test
    public void testDecodeLiteralResponseSpans2Buffer() throws Exception {
        // first buffer has partial literals we need
        final String literalResponse1 = "* 1 FETCH (BODY[] {15}\r\n" + "abcdefgh";
        final byte[] responseBytes1 = literalResponse1.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf1 = Unpooled.copiedBuffer(responseBytes1, 0, responseBytes1.length);
        final ImapClientRespReader respReader = new ImapClientRespReader(Integer.MAX_VALUE);
        final ByteBuf resultBuf1 = decodeOne(respReader, inputBuf1);
        Assert.assertEquals(inputBuf1.readableBytes(), 0, "readable bytes should be exhausted.");
        Assert.assertNull(resultBuf1, "should not return the result");

        // second round completes all
        final String literalResponse2 = "ijklm\r\n)\r\n";
        final byte[] responseBytes2 = literalResponse2.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf2 = Unpooled.copiedBuffer(responseBytes2, 0, responseBytes2.length);
        final ByteBuf resultBuf2 = decodeOne(respReader, inputBuf2);
        Assert.assertEquals(inputBuf2.readableBytes(), 0, "readable bytes should be exhausted.");
        final String result2 = resultBuf2.toString(StandardCharsets.US_ASCII);
        Assert.assertEquals(result2, literalResponse1 + literalResponse2, "data mismatched.");
    }

    /**
     * Tests parsing multiple literal responses, but the second literal '{5}' is still in first literal response count. Expects to treat them as
     * literals, also it has extra \r\n.
     *
     * @throws Exception not for this test
     */
    @Test
    public void testDecodeLiteralResponseWhenSecondLiteralStillInFirstLiteralCount() throws Exception {
        final String literalResponse = "* 1 FETCH BODY {20}\r\n" + "abc\r\n" + " BODY[HEADER]{5}\r\n" + "\r\n";
        final byte[] responseBytes = literalResponse.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf = Unpooled.copiedBuffer(responseBytes, 0, responseBytes.length);
        final ImapClientRespReader respReader = new ImapClientRespReader(Integer.MAX_VALUE);
        final ByteBuf resultBuf = decodeOne(respReader, inputBuf);
        final String result = resultBuf.toString(StandardCharsets.US_ASCII);
        Assert.assertEquals(result, "* 1 FETCH BODY {20}\r\nabc\r\n BODY[HEADER]{5}\r\n", "decode() result mismatched.");
        Assert.assertEquals(inputBuf.readableBytes(), 2, "should have 2 bytes left since it is extra.");
    }

    /**
     * Tests decode empty response.
     *
     * @throws Exception not for this test
     */
    @Test
    public void testDecodeEmptyResponse() throws Exception {
        final String literalResponse = "";
        final byte[] responseBytes = literalResponse.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf = Unpooled.copiedBuffer(responseBytes, 0, responseBytes.length);
        final ImapClientRespReader respReader = new ImapClientRespReader(Integer.MAX_VALUE);
        final ByteBuf resultBuf = decodeOne(respReader, inputBuf);
        Assert.assertNull(resultBuf, "Should return null");
        Assert.assertEquals(inputBuf.readerIndex(), 0, "ReaderIndex should not be moved.");
    }

    /**
     * Tests input buffer does not have CRLF. Expects not to loose the previous chunk and return complete response till next chunk has CRLF.
     *
     * @throws Exception not for this test
     */
    @Test
    public void testDecodeDataNoCRLFInFirstDecode() throws Exception {
        final ImapClientRespReader respReader = new ImapClientRespReader(Integer.MAX_VALUE);
        final String literalResponse1 = "NO CRLF YET";
        final byte[] responseBytes1 = literalResponse1.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf1 = Unpooled.copiedBuffer(responseBytes1, 0, responseBytes1.length);

        final String literalResponse2 = literalResponse1 + ", and here u go with CRLF!\r\n";
        final byte[] responseBytes2 = literalResponse2.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf2 = Unpooled.copiedBuffer(responseBytes2, 0, responseBytes2.length);

        final ByteBuf resultBuf1 = decodeOne(respReader, inputBuf1);
        Assert.assertNull(resultBuf1, "Should return null because not reaching a line yet");
        Assert.assertEquals(inputBuf1.readerIndex(), 0, "ReaderIndex should not be moved.");

        final ByteBuf resultBuf2 = decodeOne(respReader, inputBuf2);
        Assert.assertNotNull(resultBuf2, "Should return null because not reaching a line yet");
        Assert.assertEquals(inputBuf2.readableBytes(), 0, "should exhaust readable bytes");
        final String result = resultBuf2.toString(StandardCharsets.US_ASCII);
        Assert.assertEquals(result, literalResponse2, "decode() result mismatched.");
    }

    /**
     * Tests input buffer has "}\r\n" where there is no left curly brace, we treat it not a literal, just return as it is.
     *
     * @throws Exception not for this test
     */
    @Test
    public void testNoLeftCurly() throws Exception {
        final ImapClientRespReader respReader = new ImapClientRespReader(Integer.MAX_VALUE);
        final String literalResponse1 = "* LIST (\\Noselect) \"/\" foo}\r\n";
        final byte[] responseBytes1 = literalResponse1.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf = Unpooled.copiedBuffer(responseBytes1, 0, responseBytes1.length);

        final ByteBuf resultBuf1 = decodeOne(respReader, inputBuf);
        Assert.assertNotNull(resultBuf1, "Should return null because not reaching a line yet");
        Assert.assertEquals(inputBuf.readableBytes(), 0, "should exhaust readable bytes");
        final String result = resultBuf1.toString(StandardCharsets.US_ASCII);
        Assert.assertEquals(result, literalResponse1, "decode() result mismatched.");
    }

    /**
     * Tests input buffer has "{abc}\r\n" where curly braces do not have digits inside, we treat it not a literal, just return as it is.
     *
     * @throws Exception not for this test
     */
    @Test
    public void testNotDigitsInCurly() throws Exception {
        final ImapClientRespReader respReader = new ImapClientRespReader(Integer.MAX_VALUE);
        final String literalResponse1 = "* LIST (\\\\Noselect) \\\"/\\\" {abc}\r\n";
        final byte[] responseBytes1 = literalResponse1.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf = Unpooled.copiedBuffer(responseBytes1, 0, responseBytes1.length);

        final ByteBuf resultBuf1 = decodeOne(respReader, inputBuf);
        Assert.assertNotNull(resultBuf1, "Should return null because not reaching a line yet");
        Assert.assertEquals(inputBuf.readableBytes(), 0, "should exhaust readable bytes");
        final String result = resultBuf1.toString(StandardCharsets.US_ASCII);
        Assert.assertEquals(result, literalResponse1, "decode() result mismatched.");
    }

    /**
     * Tests input buffer that has only CR or LF. Expects it is not returning the response.
     *
     * @throws Exception not for this test
     */
    @Test
    public void testDataCrDataLF() throws Exception {
        final ImapClientRespReader respReader = new ImapClientRespReader(Integer.MAX_VALUE);
        final String literalResponse1 = "hello\rWorld\n";
        final byte[] responseBytes1 = literalResponse1.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf1 = Unpooled.copiedBuffer(responseBytes1, 0, responseBytes1.length);

        final ByteBuf resultBuf1 = decodeOne(respReader, inputBuf1);
        Assert.assertEquals(inputBuf1.readerIndex(), 12, "ReaderIndex should not be moved.");
        Assert.assertNotNull(resultBuf1, "Should return null because not seeing CRLF yet");
        final String result2 = resultBuf1.toString(StandardCharsets.US_ASCII);
        Assert.assertEquals(result2, literalResponse1, "response doesn't match");
    }

    /**
     * Tests input buffer that has the pattern of dataCRdataLFdata. Expects it is not returning the response.
     *
     * @throws Exception not for this test
     */
    @Test
    public void testDataCrDataLFData() throws Exception {
        final ImapClientRespReader respReader = new ImapClientRespReader(Integer.MAX_VALUE);
        final String literalResponse1 = "Hello\rWorld\nTomorrow";
        final byte[] responseBytes1 = literalResponse1.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf1 = Unpooled.copiedBuffer(responseBytes1, 0, responseBytes1.length);

        final ByteBuf resultBuf1 = decodeOne(respReader, inputBuf1);
        Assert.assertEquals(inputBuf1.readerIndex(), 12, "ReaderIndex should not be moved.");
        Assert.assertNotNull(resultBuf1, "Should return null because not seeing CRLF yet");

        final String result2 = resultBuf1.toString(StandardCharsets.US_ASCII);
        Assert.assertEquals(result2, "Hello\rWorld\n", "response doesn't match");

        final ByteBuf resultBuf2 = decodeOne(respReader, inputBuf1);
        Assert.assertEquals(inputBuf1.readerIndex(), 12, "ReaderIndex should not be moved.");
        Assert.assertNull(resultBuf2, "Should return null because not seeing CRLF yet");
    }

    /**
     * Tests 1st buffer ends with CR without LF, the reader index should not change. 2nd time LF comes, it should return complete result.
     *
     * @throws Exception not for this test
     */
    @Test
    public void testLFComesInNext() throws Exception {
        final String literalResponse1 = "Hello\r";
        final byte[] responseBytes1 = literalResponse1.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf1 = Unpooled.copiedBuffer(responseBytes1, 0, responseBytes1.length);

        final String literalResponse2 = literalResponse1 + "\n";
        final byte[] responseBytes2 = literalResponse2.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf2 = Unpooled.copiedBuffer(responseBytes2, 0, responseBytes2.length);

        final ImapClientRespReader respReader = new ImapClientRespReader(Integer.MAX_VALUE);
        final ByteBuf resultBuf1 = decodeOne(respReader, inputBuf1);
        Assert.assertEquals(inputBuf1.readerIndex(), 0, "ReaderIndex should not be moved.");
        Assert.assertNull(resultBuf1, "Should return null because not seeing CRLF yet");

        final ByteBuf resultBuf2 = decodeOne(respReader, inputBuf2);
        Assert.assertEquals(inputBuf2.readableBytes(), 0, "readableBytes should be exhausted.");
        Assert.assertNotNull(resultBuf2, "Should have data returned");
        final String result = resultBuf2.toString(StandardCharsets.US_ASCII);
        Assert.assertEquals(result, literalResponse2, "decode() result mismatched.");
    }

    /**
     * Tests 3 buffers comes, 1st: ends with CR. 2nd: ends with LF. 3rd: ends with CRLF. Expects only the 3rd one will get full result.
     *
     * @throws Exception not for this test
     */
    @Test
    public void testBuffer1DataCrBuffer2DataLFBuffer3DataCRLF() throws Exception {
        final String literalResponse1 = "Hello\r";
        final byte[] responseBytes1 = literalResponse1.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf1 = Unpooled.copiedBuffer(responseBytes1, 0, responseBytes1.length);

        final String literalResponse2 = literalResponse1 + "World\n";
        final byte[] responseBytes2 = literalResponse2.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf2 = Unpooled.copiedBuffer(responseBytes2, 0, responseBytes2.length);

        final String literalResponse3 = literalResponse2 + ", and here u go with CRLF!\r\n";
        final byte[] responseBytes3 = literalResponse3.getBytes(StandardCharsets.US_ASCII);
        final ByteBuf inputBuf3 = Unpooled.copiedBuffer(responseBytes3, 0, responseBytes3.length);

        final ImapClientRespReader respReader = new ImapClientRespReader(Integer.MAX_VALUE);
        final ByteBuf resultBuf1 = decodeOne(respReader, inputBuf1);
        Assert.assertEquals(inputBuf1.readerIndex(), 0, "ReaderIndex should not be moved.");
        Assert.assertNull(resultBuf1, "Should return null because not seeing CRLF yet");

        final ByteBuf resultBuf2 = decodeOne(respReader, inputBuf2);
        Assert.assertEquals(inputBuf2.readerIndex(), 12, "ReaderIndex should not be moved.");
        Assert.assertNotNull(resultBuf2, "Should return null because not seeing CRLF yet");

        final ByteBuf resultBuf3 = decodeOne(respReader, inputBuf3);
        Assert.assertEquals(inputBuf3.readableBytes(), 28, "readableBytes should be exhausted.");
        Assert.assertNotNull(resultBuf3, "Should have data returned");
        final String result = resultBuf3.toString(StandardCharsets.US_ASCII);
        Assert.assertEquals(result, literalResponse2, "decode() result mismatched.");

        final ByteBuf resultBuf4 = decodeOne(respReader, inputBuf3);
        Assert.assertEquals(inputBuf3.readableBytes(), 0, "readableBytes should be exhausted.");
        Assert.assertNotNull(resultBuf4, "Should have data returned");
        final String result2 = resultBuf4.toString(StandardCharsets.US_ASCII);
        Assert.assertEquals(result2, ", and here u go with CRLF!\r\n", "decode() result mismatched.");

    }

    /**
     * Runs one decode call on the reader, as {@link io.netty.handler.codec.ByteToMessageDecoder} does for each pass over the input.
     *
     * @param respReader the reader
     * @param inputBuf the input
     * @return the frame the call produced, or null if it produced none
     * @throws Exception on decode failure
     */
    private ByteBuf decodeOne(final ImapClientRespReader respReader, final ByteBuf inputBuf) throws Exception {
        final List<Object> out = new ArrayList<Object>();
        respReader.decode(null, inputBuf, out);
        return out.isEmpty() ? null : (ByteBuf) out.get(0);
    }

    /**
     * Feeds the input to a reader in one buffer and collects the frames it produces.
     *
     * @param input the bytes the server sends, as US-ASCII
     * @return the frames, in order
     */
    private List<String> decodeFrames(final String input) {
        final EmbeddedChannel channel = new EmbeddedChannel(new ImapClientRespReader(Integer.MAX_VALUE));
        channel.writeInbound(Unpooled.copiedBuffer(input, StandardCharsets.US_ASCII));
        return readFrames(channel);
    }

    /**
     * Collects the frames the reader has produced, then closes the channel.
     *
     * @param channel the channel holding the reader
     * @return the frames, in order
     */
    private List<String> readFrames(final EmbeddedChannel channel) {
        final List<String> frames = new ArrayList<String>();
        ByteBuf frame = channel.readInbound();
        while (frame != null) {
            frames.add(frame.toString(StandardCharsets.US_ASCII));
            frame.release();
            frame = channel.readInbound();
        }
        channel.finishAndReleaseAll();
        return frames;
    }

    /**
     * Tests that a folder name ending in {n} in the text of an untagged NO response does not open a literal, so the responses after it stay
     * separate.
     */
    @Test
    public void testStatusTextEndingInBracedCountIsNotLiteral() {
        final List<String> expected = Arrays.asList("* LIST () \"/\" \"Lists/Team{36}\"\r\n",
                "* NO Mailbox doesn't exist: Lists/Team{36}\r\n", "* LIST () \"/\" \"Lists/Other\"\r\n",
                "* STATUS \"Lists/Other\" (MESSAGES 3 UNSEEN 1)\r\n", "a3 OK List completed.\r\n");
        Assert.assertEquals(decodeFrames(String.join("", expected)), expected, "Each response should be its own frame.");
    }

    /**
     * Tests that tagged, lower-case and continuation responses whose text ends in a braced count, even after a space, do not open a literal.
     */
    @Test
    public void testStatusAndContinuationTextIsNotLiteral() {
        final List<String> expected = Arrays.asList("a1 OK done {5}\r\n", "* no such folder {5}\r\n", "* BYE {5}\r\n",
                "+ go ahead {5}\r\n", "* OK [ALERT] see {5}\r\n", "a2 OK\r\n");
        Assert.assertEquals(decodeFrames(String.join("", expected)), expected, "Each response should be its own frame.");
    }

    /**
     * Tests that a capability atom ending in {n} does not open a literal, so the tagged completion is framed instead of awaited as literal data.
     */
    @Test
    public void testBraceAfterAtomCharIsNotLiteral() {
        final List<String> expected = Arrays.asList("* CAPABILITY IMAP4rev1 IDLE X-VENDOR{28}\r\n", "a1 OK CAPABILITY completed\r\n");
        Assert.assertEquals(decodeFrames(String.join("", expected)), expected, "Each response should be its own frame.");
    }

    /**
     * Tests braced counts that are not literals: at the start of a line, with no digits, a "~" with nothing before it, after a "~" that follows an
     * atom char, a count beyond int range, a line ending in a bare LF, and a "~" or "{n}" that more text follows.
     */
    @Test
    public void testMalformedBracedCountIsNotLiteral() {
        final List<String> expected = Arrays.asList("{3}\r\n", "* LIST () \"/\" {}\r\n", "~{3}\r\n", "* 1 FETCH (BINARY[1] x~{3}\r\n",
                "* 1 FETCH (BODY[] {99999999999}\r\n", "* 1 FETCH (BODY[] {3}\n", "* 1 FETCH (X ~y {3} Z)\r\n", "a1 OK\r\n");
        Assert.assertEquals(decodeFrames(String.join("", expected)), expected, "Each line should be its own frame.");
    }

    /**
     * Tests that literals in untagged data responses frame with their data: in FETCH after "(", as a literal8 after SP, with a lower-case name
     * and twice in one response; as the mailbox name of LIST, LSUB and STATUS; and in a response whose name only starts like a status word.
     */
    @Test
    public void testDataResponseLiteralsFrameWithData() {
        final List<String> expected = Arrays.asList("* 1 FETCH (BODY[HEADER.FIELDS ({7}\r\nSUBJECT)] \"x\")\r\n",
                "* 2 FETCH (BINARY[1] ~{3}\r\nabc)\r\n", "* 345 fetch (BODY[] {2}\r\nab)\r\n", "* 4 FETCH (A {1}\r\nx B {2}\r\nyz)\r\n",
                "* LIST () \"/\" {6}\r\na {28}\r\n", "* LSUB () \"/\" {1}\r\na\r\n", "* STATUS {3}\r\na b (MESSAGES 1)\r\n", "* OKAY {2}\r\nab\r\n",
                "* NOT {1}\r\na\r\n", "a1 OK\r\n");
        Assert.assertEquals(decodeFrames(String.join("", expected)), expected, "Each response should be one frame with its literals.");
    }

    /**
     * Tests that a line ending in a braced count after SP does not open a literal unless it starts an untagged data response: not an untagged
     * status response in either case, a tagged line, a line with no SP after "*", or a line too short to hold one.
     */
    @Test
    public void testOnlyUntaggedDataResponseCarriesLiteral() {
        final List<String> expected = Arrays.asList("* OK {2}\r\n", "* no {2}\r\n", "* Bad {2}\r\n", "* BYE {2}\r\n", "* PREAUTH {2}\r\n",
                "a1 FETCH (X {2}\r\n", "*1 FETCH (X {2}\r\n", "}\r\n", "* }\r\n", "a2 OK\r\n");
        Assert.assertEquals(decodeFrames(String.join("", expected)), expected, "Each line should be its own frame.");
    }

    /**
     * Tests folder names containing {n}: quoted in LIST and STATUS, and echoed unquoted in status text even after a space, are not literals, while
     * the same name sent as a literal still frames with its data.
     */
    @Test
    public void testFolderNamesContainingBracedCount() {
        final List<String> expected = Arrays.asList("* LIST () \"/\" \"x{28}\"\r\n", "* LIST () \"/\" \"Lists/a {28}\"\r\n",
                "* STATUS \"a {28}\" (MESSAGES 1)\r\n", "* NO Mailbox doesn't exist: Lists/a {28}\r\n",
                "a1 NO [NONEXISTENT] Unknown folder: {28}\r\n", "* LIST () \"/\" {6}\r\na {28}\r\n", "a2 OK LIST completed\r\n");
        Assert.assertEquals(decodeFrames(String.join("", expected)), expected, "Each response should be its own frame.");
    }

    /**
     * Tests that a braced count at the very start of a line after a literal, where no SP or "(" precedes it, or after a non-digit, does not open a
     * literal, and that a bare LF line is a frame of its own.
     */
    @Test
    public void testBracedCountWithoutTokenStartIsNotLiteral() {
        final List<String> expected = Arrays.asList("* 1 FETCH (A {1}\r\nx12}\r\n", "* 1 FETCH (A {1}\r\nx{5}\r\n", "* 1 FETCH (A {1}\r\nx~{5}\r\n",
                "* 1 FETCH (A )}\r\n", "\n", "a1 OK\r\n");
        Assert.assertEquals(decodeFrames(String.join("", expected)), expected, "Each response should be its own frame.");
    }

    /**
     * Tests that a literal arriving in many reads is framed whole in a buffer sized to the response, rather than in one left oversized by
     * repeated doubling.
     */
    @Test
    public void testLargeLiteralBufferFitsResponse() {
        final StringBuilder literal = new StringBuilder();
        for (int i = 0; i < (1 << 20); i++) {
            literal.append((char) ('a' + i % 26));
        }
        final String response = "* 1 FETCH (BODY[] {" + literal.length() + "}\r\n" + literal + ")\r\n";
        final byte[] input = response.getBytes(StandardCharsets.US_ASCII);
        final EmbeddedChannel channel = new EmbeddedChannel(new ImapClientRespReader(Integer.MAX_VALUE));
        final int read = 16 * 1024;
        for (int off = 0; off < input.length; off += read) {
            channel.writeInbound(Unpooled.wrappedBuffer(input, off, Math.min(read, input.length - off)));
        }
        final ByteBuf frame = channel.readInbound();
        final String framed = frame.toString(StandardCharsets.US_ASCII);
        final int capacity = frame.capacity();
        frame.release();
        channel.finishAndReleaseAll();
        Assert.assertEquals(framed, response, "The response should be one frame with its literal.");
        Assert.assertTrue(capacity <= input.length + 16, "The buffer should fit the response, but its capacity is " + capacity);
    }

    /**
     * Tests that a literal announcing more than the limit fails the read, that its response is dropped through a later literal and its last line,
     * and that the responses after it are framed.
     */
    @Test
    public void testLiteralOverLimitFailsAndDropsResponse() {
        final EmbeddedChannel channel = new EmbeddedChannel(new ImapClientRespReader(Integer.MAX_VALUE, 4));
        final ImapLiteralTooLongException e = Assert.expectThrows(ImapLiteralTooLongException.class, () -> channel.writeInbound(
                Unpooled.copiedBuffer("* 1 FETCH (A {4}\r\nabcd B {5}\r\nab", StandardCharsets.US_ASCII)));
        Assert.assertEquals(e.getMessage(), "literal length (5) exceeds the allowed maximum (4)", "Exception message mismatched.");
        final String rest = "cde C {9}\r\n123456789 D {2}\r\nxy)\r\n* 2 FETCH (A {4}\r\nabcd)\r\na1 OK\r\n";
        channel.writeInbound(Unpooled.copiedBuffer(rest, StandardCharsets.US_ASCII));
        Assert.assertEquals(readFrames(channel), Arrays.asList("* 2 FETCH (A {4}\r\nabcd)\r\n", "a1 OK\r\n"),
                "Only the responses after the dropped one should be framed.");
    }

    /**
     * Tests that a line longer than the maximum inside a dropped response ends the dropping, so the responses after it are framed.
     */
    @Test
    public void testTooLongLineInDroppedResponseEndsDropping() {
        final EmbeddedChannel channel = new EmbeddedChannel(new ImapClientRespReader(16, 1));
        Assert.expectThrows(TooLongFrameException.class,
                () -> channel.writeInbound(Unpooled.copiedBuffer("* 1 FETCH (A {2}\r\nab", StandardCharsets.US_ASCII)));
        Assert.expectThrows(TooLongFrameException.class,
                () -> channel.writeInbound(Unpooled.copiedBuffer(" 12345678901234567\r\n", StandardCharsets.US_ASCII)));
        channel.writeInbound(Unpooled.copiedBuffer("b1 OK\r\n", StandardCharsets.US_ASCII));
        Assert.assertEquals(readFrames(channel), Arrays.asList("b1 OK\r\n"), "The response after the dropped one should be framed.");
    }

    /**
     * Tests that a literal after the first in a response, which the buffer allocated for the first has no room for, is framed in a buffer grown
     * once to fit it.
     */
    @Test
    public void testLaterLiteralGrowsBufferToFit() {
        final StringBuilder literal = new StringBuilder();
        for (int i = 0; i < 70000; i++) {
            literal.append((char) ('a' + i % 26));
        }
        final String response = "* 1 FETCH (A {1}\r\nx B {" + literal.length() + "}\r\n" + literal + ")\r\n";
        final byte[] input = response.getBytes(StandardCharsets.US_ASCII);
        final EmbeddedChannel channel = new EmbeddedChannel(new ImapClientRespReader(Integer.MAX_VALUE));
        final int read = 16 * 1024;
        for (int off = 0; off < input.length; off += read) {
            channel.writeInbound(Unpooled.wrappedBuffer(input, off, Math.min(read, input.length - off)));
        }
        final ByteBuf frame = channel.readInbound();
        final String framed = frame.toString(StandardCharsets.US_ASCII);
        final int capacity = frame.capacity();
        frame.release();
        channel.finishAndReleaseAll();
        Assert.assertEquals(framed, response, "The response should be one frame with both literals.");
        Assert.assertTrue(capacity <= input.length + 16, "The buffer should fit the response, but its capacity is " + capacity);
    }

    /**
     * Tests that an unbalanced quote in a data response, as a server that does not escape a quote inside a string would send, does not hide the
     * literal that ends the line.
     */
    @Test
    public void testUnbalancedQuoteInDataResponseKeepsLiteral() {
        final List<String> expected = Arrays.asList("* 1 FETCH (X \"a\"b\" BODY[] {3}\r\nabc)\r\n", "a1 OK\r\n");
        Assert.assertEquals(decodeFrames(String.join("", expected)), expected, "The response should be one frame with its literal.");
    }

    /**
     * Tests that a braced count in or after a response code is not a literal, whatever the code and whether or not it is closed on its line.
     */
    @Test
    public void testBracedCountInRespCodeIsNotLiteral() {
        final List<String> expected = Arrays.asList("* OK [{5}\r\n", "a1 OK [)x0(% {7}\r\n", "* OK [CAPABILITY IMAP4rev1 X {28}\r\n",
                "* OK [UIDVALIDITY 3] x {5}\r\n", "* NO [BADCHARSET ({5}\r\n", "a3 OK\r\n");
        Assert.assertEquals(decodeFrames(String.join("", expected)), expected, "Each response should be its own frame.");
    }

    /**
     * Tests that responses arriving one byte per read frame the same as in one read, so the scan resumes where the last read stopped.
     */
    @Test
    public void testResponsesSplitIntoSingleByteReads() {
        final List<String> expected = Arrays.asList("* 12 FETCH (A {5}\r\nUTF-8 B {1}\r\nx)\r\n", "* 1 FETCH (BODY[] ~{3}\r\nabc)\r\n",
                "* NO Mailbox doesn't exist: Lists/Team{5}\r\n", "a1 OK\r\n");
        final EmbeddedChannel channel = new EmbeddedChannel(new ImapClientRespReader(Integer.MAX_VALUE));
        final byte[] input = String.join("", expected).getBytes(StandardCharsets.US_ASCII);
        for (final byte b : input) {
            channel.writeInbound(Unpooled.wrappedBuffer(new byte[] { b }));
        }
        Assert.assertEquals(readFrames(channel), expected, "Each response should be its own frame.");
    }

    /**
     * Tests that a line longer than the maximum, with its end in the same read, fails the read and the responses after it are still framed.
     */
    @Test
    public void testTooLongLineWithItsEndFails() {
        final EmbeddedChannel channel = new EmbeddedChannel(new ImapClientRespReader(8));
        final TooLongFrameException e = Assert.expectThrows(TooLongFrameException.class,
                () -> channel.writeInbound(Unpooled.copiedBuffer("a1 123456789\r\nb1 OK\r\n", StandardCharsets.US_ASCII)));
        Assert.assertEquals(e.getMessage(), "frame length (12) exceeds the allowed maximum (8)", "Exception message mismatched.");
        channel.writeInbound(Unpooled.copiedBuffer("c1 OK\r\n", StandardCharsets.US_ASCII));
        Assert.assertEquals(readFrames(channel), Arrays.asList("b1 OK\r\n", "c1 OK\r\n"), "The responses after the long line should be framed.");
    }

    /**
     * Tests that a line longer than the maximum after a literal drops the whole response, literal included.
     */
    @Test
    public void testTooLongLineAfterLiteralDropsResponse() {
        final EmbeddedChannel channel = new EmbeddedChannel(new ImapClientRespReader(16));
        final TooLongFrameException e = Assert.expectThrows(TooLongFrameException.class,
                () -> channel.writeInbound(Unpooled.copiedBuffer("* 1 FETCH (X {2}\r\nxy 12345678901234567\r\n", StandardCharsets.US_ASCII)));
        Assert.assertEquals(e.getMessage(), "frame length (18) exceeds the allowed maximum (16)", "Exception message mismatched.");
        channel.writeInbound(Unpooled.copiedBuffer("b1 OK\r\n", StandardCharsets.US_ASCII));
        Assert.assertEquals(readFrames(channel), Arrays.asList("b1 OK\r\n"), "Only the response after the dropped one should be framed.");
    }

    /**
     * Tests that a line exceeding the maximum before its end arrives fails the read once, and the rest of it is skipped up to its end.
     */
    @Test
    public void testTooLongLineWithoutItsEndIsSkipped() {
        final EmbeddedChannel channel = new EmbeddedChannel(new ImapClientRespReader(8));
        final TooLongFrameException e = Assert.expectThrows(TooLongFrameException.class,
                () -> channel.writeInbound(Unpooled.copiedBuffer("a1 123456789", StandardCharsets.US_ASCII)));
        Assert.assertEquals(e.getMessage(), "frame length (12) exceeds the allowed maximum (8)", "Exception message mismatched.");
        channel.writeInbound(Unpooled.copiedBuffer("still a1", StandardCharsets.US_ASCII));
        channel.writeInbound(Unpooled.copiedBuffer(" more\r\nb1 OK\r\n", StandardCharsets.US_ASCII));
        Assert.assertEquals(readFrames(channel), Arrays.asList("b1 OK\r\n"), "Only the response after the long line should be framed.");
    }
}

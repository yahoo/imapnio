package com.yahoo.imapnio.async.client;

import com.yahoo.imapnio.client.ImapClientRespReader;

/**
 * Class for IMAP Client connection and channel settings.
 */
public final class ImapAsyncSessionConfig {

    /** Default connection timeout value in milliseconds. */
    public static final int DEFAULT_CONNECTION_TIMEOUT_MILLIS = 10000;

    /** Default IMAP command response read from server timeout value in milliseconds. */
    public static final int DEFAULT_READ_TIMEOUT_MILLIS = 10000;

    /** Default for the largest literal read from the server, in bytes. */
    public static final int DEFAULT_MAX_LITERAL_BYTES = ImapClientRespReader.DEFAULT_MAX_LITERAL_BYTES;

    /**
     * Maximum time in milliseconds for opening a connection, this maps to CONNECT_TIMEOUT_MILLIS in {@code ChannelOption}, it will be used when
     * establishing a connection.
     */
    private int connectionTimeoutMillis = DEFAULT_CONNECTION_TIMEOUT_MILLIS;

    /**
     * Maximum time in milliseconds for read timeout. The maximum time allowing no responses from server since client command sent.
     */
    private int readTimeoutMillis = DEFAULT_READ_TIMEOUT_MILLIS;

    /**
     * Largest literal, such as a message body, read from the server, in bytes. The buffer for a literal is allocated at its announced size before
     * its bytes arrive, so this is also the most a session allocates on the server's word. A command whose response announces a larger literal
     * fails.
     */
    private int maxLiteralBytes = DEFAULT_MAX_LITERAL_BYTES;

    /**
     * @return Maximum time for opening a connection
     */
    public int getConnectionTimeoutMillis() {
        return connectionTimeoutMillis;
    }

    /**
     * Sets the maximum time for opening a connection in milliseconds.
     *
     * @param connectionTimeoutMillis time in milliseconds
     */
    public void setConnectionTimeoutMillis(final int connectionTimeoutMillis) {
        this.connectionTimeoutMillis = connectionTimeoutMillis;
    }

    /**
     * @return Maximum time for read timeout
     */
    public int getReadTimeoutMillis() {
        return readTimeoutMillis;
    }

    /**
     * Sets the maximum time for read timeout, this means the time waiting for server to respond.
     *
     * @param readTimeoutMillis time in milliseconds
     */
    public void setReadTimeoutMillis(final int readTimeoutMillis) {
        this.readTimeoutMillis = readTimeoutMillis;
    }

    /**
     * @return largest literal read from the server, in bytes
     */
    public int getMaxLiteralBytes() {
        return maxLiteralBytes;
    }

    /**
     * Sets the largest literal, such as a message body, read from the server. A command whose response announces a larger literal fails, so set it
     * to the largest message the application fetches. A negative value fails the creation of the session.
     *
     * @param maxLiteralBytes size in bytes
     */
    public void setMaxLiteralBytes(final int maxLiteralBytes) {
        this.maxLiteralBytes = maxLiteralBytes;
    }
}

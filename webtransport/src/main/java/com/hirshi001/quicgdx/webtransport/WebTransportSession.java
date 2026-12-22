package com.hirshi001.quicgdx.webtransport;

import com.hirshi001.quicgdx.engine.EngineConnection;

/**
 * A WebTransport session with one client, typically a page in a browser. Like a QUIC connection, it carries any number of
 * {@link WebTransportStream streams}, which are reliable and ordered, and datagrams, which are neither.
 */
public interface WebTransportSession {
	/** The host, and port if any, that the client asked for. Like the Host header of an ordinary web request. */
	String authority ();

	/** The path, with any query, that the client asked for, such as {@code /game?room=4}. */
	String path ();

	/** The origin of the web page that opened the session, such as {@code https://example.com}, or null if none was sent. */
	String origin ();

	/** The QUIC connection the session runs on. */
	EngineConnection connection ();

	/** Whether the session is established and has not ended. */
	boolean isOpen ();

	/**
	 * Opens a stream to the peer.
	 *
	 * @param bidirectional whether the peer can send on the stream too
	 * @param listener receives the stream's events; may be null
	 * @throws IllegalStateException if the session is not open
	 */
	WebTransportStream openStream (boolean bidirectional, WebTransportStreamListener listener);

	/**
	 * Sends a datagram: a single message that may be lost, duplicated or arrive out of order, but is never held up behind
	 * other data.
	 *
	 * @return false if the datagram was dropped without being sent, because the session is not open or it is longer than
	 *         {@link #maxDatagramSize()}
	 */
	boolean sendDatagram (byte[] data, int offset, int length);

	/** The longest datagram that can currently be sent, in bytes, or 0 if datagrams cannot be sent. */
	int maxDatagramSize ();

	/**
	 * Ends the session and all its streams at once. Data not yet delivered is discarded. The listener's
	 * {@link WebTransportSessionListener#onClosed} is called before this returns. The connection is left for the client to
	 * close.
	 *
	 * @param errorCode an application-defined code that is sent to the peer, from 0 to 4294967295
	 * @param reason a short explanation that is sent to the peer, of at most 1024 bytes as UTF-8; may be empty
	 */
	void close (long errorCode, String reason);

	/**
	 * Sets what decides the order in which the session's streams and datagrams are sent when not everything can be at
	 * once, or with null restores the usual order.
	 */
	void setSendScheduler (WebTransportSendScheduler scheduler);

	/** An object the application has associated with this session, such as its player. */
	Object getUserObject ();

	void setUserObject (Object userObject);
}

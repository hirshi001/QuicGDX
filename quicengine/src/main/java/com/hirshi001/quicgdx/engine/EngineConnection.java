package com.hirshi001.quicgdx.engine;

/**
 * A QUIC connection to one peer, belonging to a {@link QuicEngine}. It carries any number of {@link EngineStream streams}, which are
 * reliable and ordered, and datagrams, which are neither.
 */
public interface EngineConnection {
	/**
	 * The application protocol (ALPN) the two sides agreed on, or null until the handshake has completed. An engine that
	 * accepts several protocols uses this to tell what a connection speaks.
	 */
	String applicationProtocol ();

	/** Whether the handshake has completed and the connection has not yet closed. */
	boolean isConnected ();

	/**
	 * Opens a stream to the peer. This can be called as soon as the connection exists: anything written before the connection
	 * is established, or while the peer's limit on open streams is reached, is sent once that becomes possible.
	 *
	 * @param bidirectional whether the peer can send on the stream too. If not, {@code listener} only hears about the peer
	 *           refusing the stream.
	 * @param listener receives the stream's events; may be null
	 */
	EngineStream openStream (boolean bidirectional, EngineStreamListener listener);

	/**
	 * Sends a datagram: a single message that may be lost, duplicated or arrive out of order, but is never held up behind
	 * other data. Suited to state that is soon out of date, such as positions.
	 *
	 * @return false if the datagram was dropped without being sent, because the connection is not established, the peer does
	 *         not accept datagrams, or it is longer than {@link #maxDatagramSize()}
	 */
	boolean sendDatagram (byte[] data, int offset, int length);

	/** The longest datagram that can currently be sent, in bytes, or 0 if datagrams cannot be sent. This can change over time. */
	int maxDatagramSize ();

	/**
	 * Closes the connection and all its streams at once. Data not yet delivered is discarded; to end cleanly,
	 * {@link EngineStream#finish() finish} the streams and wait for the peer to do the same.
	 *
	 * @param errorCode an application-defined code that is sent to the peer, 0 or greater
	 * @param reason a short explanation that is sent to the peer; may be empty
	 */
	void close (long errorCode, String reason);

	/**
	 * Sets what decides the order in which the connection's streams and datagrams are sent when not everything can be at
	 * once, or with null restores the usual order.
	 */
	void setSendScheduler (EngineSendScheduler scheduler);

	/** An object the application has associated with this connection, such as its player. */
	Object getUserObject ();

	void setUserObject (Object userObject);
}

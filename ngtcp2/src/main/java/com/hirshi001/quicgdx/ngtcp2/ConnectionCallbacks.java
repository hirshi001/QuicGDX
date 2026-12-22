package com.hirshi001.quicgdx.ngtcp2;

/**
 * What a {@link NativeConnection} reports to Java. Every method is called from native code, and only while one of
 * {@link NativeConnection#read}, {@link NativeConnection#write} or {@link NativeConnection#handleExpiry} is running for that
 * connection.
 * <p>
 * Implementations should not throw: an exception makes the native call fail and leaves the connection unusable.
 */
public interface ConnectionCallbacks {
	void onHandshakeCompleted ();

	/** The peer opened a stream. */
	void onStreamOpened (long streamId);

	/**
	 * The peer sent stream data, the first {@code length} bytes of {@code data}. The array is reused for every call and is only
	 * valid during this one.
	 *
	 * @param fin whether this is the end of what the peer will send on the stream; {@code length} may then be 0
	 */
	void onStreamData (long streamId, byte[] data, int length, boolean fin);

	/** The peer abandoned its sending on a stream. */
	void onStreamReset (long streamId, long errorCode);

	/** The peer asked this side to stop sending on a stream, which has been done. */
	void onStreamStopSending (long streamId, long errorCode);

	/** A stream has ended in both directions and no longer exists. */
	void onStreamClosed (long streamId);

	/**
	 * The peer sent a datagram, the first {@code length} bytes of {@code data}. The array is reused for every call and is only
	 * valid during this one.
	 */
	void onDatagram (byte[] data, int length);

	/**
	 * Called when the connection needs a Connection ID of its own, including its first, which is needed while the
	 * connection is still being created. The array holds random bytes, and any of them may be changed; what it holds on
	 * return is the ID. The ID is then reported through {@link #onConnectionIdIssued}, except for the first.
	 */
	default void onNewConnectionId (byte[] connectionId) {
	}

	/** Packets addressed to this Connection ID now belong to this connection. */
	void onConnectionIdIssued (byte[] connectionId);

	/** Packets addressed to this Connection ID no longer belong to this connection. */
	void onConnectionIdRetired (byte[] connectionId);
}

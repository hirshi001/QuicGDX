package com.hirshi001.quicgdx;

/** Receives the events of one {@link QuicConnection}. Every method does nothing by default. */
public interface ConnectionListener {
	/**
	 * A connection this side started has completed its handshake. Not called for connections accepted by a server, which are
	 * already established when {@link ConnectionAcceptor#accept} is called.
	 */
	default void onConnected (QuicConnection connection) {
	}

	/**
	 * The peer opened a stream.
	 *
	 * @return the listener for the stream, or null to refuse it
	 */
	default StreamListener onStreamOpened (QuicConnection connection, QuicStream stream) {
		return null;
	}

	/**
	 * The peer sent a datagram. The array belongs to the library and is only valid during this call; copy what needs to be
	 * kept.
	 */
	default void onDatagram (QuicConnection connection, byte[] data, int offset, int length) {
	}

	/**
	 * The connection has ended, for any reason, including a connection attempt that never succeeded. This is always the last
	 * event for a connection, and no event follows for any of its streams.
	 */
	default void onClosed (QuicConnection connection, CloseReason reason) {
	}
}

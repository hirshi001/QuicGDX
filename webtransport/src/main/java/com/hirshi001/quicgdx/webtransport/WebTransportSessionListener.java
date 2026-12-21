package com.hirshi001.quicgdx.webtransport;

import com.hirshi001.quicgdx.engine.EngineCloseReason;

/** Receives the events of one {@link WebTransportSession}. Every method does nothing by default. */
public interface WebTransportSessionListener {
	/**
	 * The peer opened a stream.
	 *
	 * @return the listener for the stream, or null to refuse it
	 */
	default WebTransportStreamListener onStreamOpened (WebTransportSession session, WebTransportStream stream) {
		return null;
	}

	/**
	 * The peer sent a datagram. The array belongs to the library and is only valid during this call; copy what needs to be
	 * kept.
	 */
	default void onDatagram (WebTransportSession session, byte[] data, int offset, int length) {
	}

	/**
	 * The session has ended: one side closed it, or the connection under it was lost, in which case the reason is the
	 * connection's. This is always the last event for a session, and no event follows for any of its streams.
	 */
	default void onClosed (WebTransportSession session, EngineCloseReason reason) {
	}
}

package com.hirshi001.quicgdx;

/** Receives the events of one {@link QuicStream}. Every method does nothing by default. */
public interface StreamListener {
	/**
	 * The peer sent bytes. The array belongs to the library and is only valid during this call; copy what needs to be kept.
	 */
	default void onData (QuicStream stream, byte[] data, int offset, int length) {
	}

	/** The peer ended its sending cleanly. All its data has been reported. */
	default void onFinished (QuicStream stream) {
	}

	/** The peer abandoned its sending. Data it sent may never have been reported. */
	default void onReset (QuicStream stream, int errorCode) {
	}

	/** The peer will not read any more, so this side's sending has been stopped. */
	default void onStopped (QuicStream stream, int errorCode) {
	}
}

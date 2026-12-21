package com.hirshi001.quicgdx.engine;

/** Receives the events of one {@link EngineStream}. Every method does nothing by default. */
public interface EngineStreamListener {
	/**
	 * The peer sent bytes. The array belongs to the library and is only valid during this call; copy what needs to be kept.
	 */
	default void onData (EngineStream stream, byte[] data, int offset, int length) {
	}

	/** The peer ended its sending cleanly. All its data has been reported. */
	default void onFinished (EngineStream stream) {
	}

	/** The peer abandoned its sending. Data it sent may never have been reported. */
	default void onReset (EngineStream stream, long errorCode) {
	}

	/** The peer will not read any more, so this side's sending has been stopped. */
	default void onStopped (EngineStream stream, long errorCode) {
	}
}

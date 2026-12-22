package com.hirshi001.quicgdx.engine;

/**
 * A reliable, ordered stream of bytes within a {@link EngineConnection}. Streams are independent: data lost on one never delays
 * another. A stream is a sequence of bytes, not of messages, so one write may arrive split across several
 * {@link EngineStreamListener#onData} calls, or joined with its neighbours.
 * <p>
 * Each direction of a stream ends separately: this side ends its sending with {@link #finish()} or {@link #reset(int)}, and
 * hears of the peer ending theirs through {@link EngineStreamListener}.
 */
public interface EngineStream {
	EngineConnection connection ();

	/**
	 * The stream's QUIC stream ID, or -1 for a stream this side opened that the peer does not allow yet. Protocols layered
	 * on QUIC, such as HTTP/3, refer to streams by these.
	 */
	long id ();

	/** Whether both sides can send. If not, only the side that opened the stream can. */
	boolean isBidirectional ();

	/** Whether this side opened the stream. */
	boolean isLocal ();

	/** Replaces the listener given when the stream was opened or accepted. */
	void setListener (EngineStreamListener listener);

	/**
	 * Queues bytes to be sent. This never blocks: what the peer is not yet ready to receive stays queued, which
	 * {@link #bufferedBytes()} reports. The array is copied, and can be reused once this returns.
	 *
	 * @throws IllegalStateException if this side cannot send on the stream, or has already finished or reset it
	 */
	void write (byte[] data, int offset, int length);

	/** The number of bytes written but not yet sent. A sender producing data faster than the peer reads it should watch this. */
	long bufferedBytes ();

	/** Ends this side's sending cleanly. Everything written is still delivered, followed by {@link EngineStreamListener#onFinished}. */
	void finish ();

	/**
	 * Abandons this side's sending. Bytes not yet delivered may be discarded, and the peer receives
	 * {@link EngineStreamListener#onReset}.
	 *
	 * @param errorCode an application-defined code that is sent to the peer, 0 or greater
	 */
	void reset (long errorCode);

	/**
	 * Tells the peer to stop sending, because this side will not read any more. No further data is reported.
	 *
	 * @param errorCode an application-defined code that is sent to the peer, 0 or greater
	 */
	void stopReading (long errorCode);

	/** An object associated with this stream by whoever is using it. */
	Object getUserObject ();

	void setUserObject (Object userObject);
}

package com.hirshi001.quicgdx.webtransport;

/**
 * A reliable, ordered stream of bytes within a {@link WebTransportSession}. It behaves as a QUIC stream does: a sequence of
 * bytes, not of messages, whose two directions end separately.
 */
public interface WebTransportStream {
	WebTransportSession session ();

	/** Whether both sides can send. If not, only the side that opened the stream can. */
	boolean isBidirectional ();

	/** Whether this side opened the stream. */
	boolean isLocal ();

	/** Replaces the listener given when the stream was opened or accepted. */
	void setListener (WebTransportStreamListener listener);

	/**
	 * Queues bytes to be sent. This never blocks: what the peer is not yet ready to receive stays queued, which
	 * {@link #bufferedBytes()} reports. The array is copied.
	 *
	 * @throws IllegalStateException if this side cannot send on the stream, or has already finished or reset it
	 */
	void write (byte[] data, int offset, int length);

	/** The number of bytes written but not yet sent. */
	long bufferedBytes ();

	/** Ends this side's sending cleanly. Everything written is still delivered. */
	void finish ();

	/**
	 * Abandons this side's sending. Bytes not yet delivered may be discarded.
	 *
	 * @param errorCode an application-defined code that is sent to the peer, from 0 to 4294967295
	 */
	void reset (long errorCode);

	/**
	 * Tells the peer to stop sending, because this side will not read any more. No further data is reported.
	 *
	 * @param errorCode an application-defined code that is sent to the peer, from 0 to 4294967295
	 */
	void stopReading (long errorCode);

	/** An object associated with this stream by whoever is using it. */
	Object getUserObject ();

	void setUserObject (Object userObject);
}

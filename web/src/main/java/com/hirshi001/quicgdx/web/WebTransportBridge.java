package com.hirshi001.quicgdx.web;

/**
 * One WebTransport connection, as the object made by {@link WebTransportScript} presents it. The browser does its work
 * between calls and queues what happened as events, which are read here one at a time.
 * <p>
 * Numbers that may exceed an {@code int}, which are error codes and byte counts, are doubles, as they are in JavaScript.
 */
public interface WebTransportBridge {
	/** Moves to the next event. Returns false, leaving nothing to read, if there is none. */
	boolean next ();

	/** The current event's kind: one of the constants of {@link WebTransportScript}. */
	int type ();

	/** The stream the current event is about. */
	int stream ();

	/** The current event's error code, or for {@link WebTransportScript#STREAM_OPENED} whether the stream is two-way. */
	double code ();

	/** The current event's message. Never null. */
	String text ();

	/** How many bytes the current event carries. */
	int dataLength ();

	/** Copies the current event's bytes to the start of {@code dest}. */
	void data (byte[] dest);

	/** Opens a stream and returns the number events will know it by. */
	int openStream (boolean bidirectional);

	void write (int stream, byte[] data, int offset, int length);

	/** How many bytes written to the stream the browser has yet to take. */
	double buffered (int stream);

	void finish (int stream);

	void reset (int stream, double errorCode);

	void stopReading (int stream, double errorCode);

	/** Lets go of a stream that has ended in both directions. */
	void forget (int stream);

	boolean sendDatagram (byte[] data, int offset, int length);

	int maxDatagramSize ();

	void close (double errorCode, String reason);
}

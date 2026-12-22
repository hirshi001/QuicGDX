package com.hirshi001.quicgdx;

/**
 * A {@link SendScheduler}'s answer: what goes into the packet next. Made with {@link #of}, {@link #hold()} or
 * {@link #usual()}. An answer is reused, and must not be kept after it has been returned.
 */
public final class SendBudget {
	/** Implemented by streams that keep an answer of their own, so that {@link #of} has no need to make one. */
	public interface Holder {
		SendBudget sendBudget ();
	}

	private static final SendBudget HOLD = new SendBudget(), USUAL = new SendBudget();
	static {
		HOLD.hold = true;
	}

	private QuicStream stream;
	private int limit;
	private boolean hold;

	/** For streams that keep one to be reused. Schedulers use {@link #of}. */
	public SendBudget () {
	}

	/** Send from this stream next, as much as fits. */
	public static SendBudget of (QuicStream stream) {
		return set(stream, 0);
	}

	/**
	 * Send from this stream next, but no more than {@code maxBytes} of this packet. A limit is the most that is sent, not
	 * a promise: the peer may not be ready for as much.
	 * @throws IllegalArgumentException if {@code maxBytes} is not above zero
	 */
	public static SendBudget of (int maxBytes, QuicStream stream) {
		if (maxBytes <= 0) throw new IllegalArgumentException("maxBytes must be above zero: " + maxBytes);
		return set(stream, maxBytes);
	}

	private static SendBudget set (QuicStream stream, int limit) {
		if (stream == null) throw new IllegalArgumentException("stream must not be null");
		SendBudget budget = stream instanceof Holder ? ((Holder)stream).sendBudget() : new SendBudget();
		budget.stream = stream;
		budget.limit = limit;
		budget.hold = false;
		return budget;
	}

	/**
	 * Put nothing more of the application's into this packet. As the first answer for a packet, nothing of the
	 * application's is sent at all. What is kept back stays waiting, and the scheduler is asked again at the next update.
	 * What the connection itself needs to send, such as acknowledgements, is not held, so the connection stays alive.
	 */
	public static SendBudget hold () {
		return HOLD;
	}

	/**
	 * The usual order for the rest of this packet. As the first answer for a packet that is the datagrams that are waiting
	 * and then the streams in turn; after a stream has been named, it is the streams not named, in turn. Returning null
	 * means the same.
	 */
	public static SendBudget usual () {
		return USUAL;
	}

	/** Send from this answer's stream, and then {@link #hold()} the rest. */
	public SendBudget thenHold () {
		if (stream == null) return HOLD;
		hold = true;
		return this;
	}

	/** The stream to send from, or null if none was named. */
	public QuicStream stream () {
		return stream;
	}

	/** The most bytes to send from the stream, or 0 for as much as fits. */
	public int limit () {
		return limit;
	}

	/** Whether nothing more of the application's should go into the packet. */
	public boolean holds () {
		return hold;
	}
}

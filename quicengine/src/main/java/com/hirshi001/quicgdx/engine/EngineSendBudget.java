package com.hirshi001.quicgdx.engine;

/**
 * A {@link EngineSendScheduler}'s answer: what goes into the packet next. Made with {@link #of}, {@link #hold()} or
 * {@link #usual()}. An answer is reused, and must not be kept after it has been returned.
 */
public final class EngineSendBudget {
	/** Implemented by streams that keep an answer of their own, so that {@link #of} has no need to make one. */
	public interface Holder {
		EngineSendBudget sendBudget ();
	}

	private static final EngineSendBudget HOLD = new EngineSendBudget(), USUAL = new EngineSendBudget();
	static {
		HOLD.hold = true;
	}

	private EngineStream stream;
	private int limit;
	private boolean hold;

	/** For streams that keep one to be reused. Schedulers use {@link #of}. */
	public EngineSendBudget () {
	}

	/** Send from this stream next, as much as fits. */
	public static EngineSendBudget of (EngineStream stream) {
		return set(stream, 0);
	}

	/**
	 * Send from this stream next, but no more than {@code maxBytes} of this packet. A limit is the most that is sent, not
	 * a promise: the peer may not be ready for as much.
	 * @throws IllegalArgumentException if {@code maxBytes} is not above zero
	 */
	public static EngineSendBudget of (int maxBytes, EngineStream stream) {
		if (maxBytes <= 0) throw new IllegalArgumentException("maxBytes must be above zero: " + maxBytes);
		return set(stream, maxBytes);
	}

	private static EngineSendBudget set (EngineStream stream, int limit) {
		if (stream == null) throw new IllegalArgumentException("stream must not be null");
		EngineSendBudget budget = stream instanceof Holder ? ((Holder)stream).sendBudget() : new EngineSendBudget();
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
	public static EngineSendBudget hold () {
		return HOLD;
	}

	/**
	 * The usual order for the rest of this packet. As the first answer for a packet that is the datagrams that are waiting
	 * and then the streams in turn; after a stream has been named, it is the streams not named, in turn. Returning null
	 * means the same.
	 */
	public static EngineSendBudget usual () {
		return USUAL;
	}

	/** Send from this answer's stream, and then {@link #hold()} the rest. */
	public EngineSendBudget thenHold () {
		if (stream == null) return HOLD;
		hold = true;
		return this;
	}

	/** The stream to send from, or null if none was named. */
	public EngineStream stream () {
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

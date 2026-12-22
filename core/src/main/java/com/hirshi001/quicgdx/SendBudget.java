package com.hirshi001.quicgdx;

/** The room in the packet a {@link SendScheduler} is being asked about, and its say in how much of it a stream gets. */
public interface SendBudget {
	/**
	 * Roughly how many bytes of stream data the packet still has room for. An estimate: what is actually sent can be a
	 * little less.
	 */
	int remaining ();

	/**
	 * Has the stream the scheduler is about to answer with given at most this many bytes of the packet. Without a limit it
	 * is given as much as fits. A limit is the most that will be sent, not a promise: the peer may not be ready for as
	 * much.
	 * @throws IllegalArgumentException if {@code maxBytes} is not above zero
	 */
	void limit (int maxBytes);

	/**
	 * Keeps everything else of the application's out of the packet: after the stream the scheduler is about to answer
	 * with, if it names one, nothing more is added, and with none named so far, nothing of the application's is sent at
	 * all. What is kept back stays waiting, and the scheduler is asked about it again at the next update.
	 * <p>
	 * What the connection itself needs to send, such as acknowledgements, is not held back, so the connection stays alive.
	 */
	void hold ();
}

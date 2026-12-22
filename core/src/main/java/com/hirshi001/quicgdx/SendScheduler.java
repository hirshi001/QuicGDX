package com.hirshi001.quicgdx;

import java.util.List;

/**
 * Decides what a connection sends first when it cannot send everything at once. Without one, datagrams go ahead of
 * streams, and streams take turns, each getting an equal share.
 * <p>
 * A scheduler matters only while a connection is held back, by a slow network or a slow peer. With little to send,
 * everything goes out together and the scheduler is not asked. It orders sending only; what arrives is up to the other
 * side.
 * <p>
 * For example, to send streams in the order of a priority the application keeps for each:
 *
 * <pre>
 * connection.setSendScheduler((c, ready, datagramWaiting, budget) -> {
 * 	if (datagramWaiting) return null; // datagrams first
 * 	QuicStream best = null;
 * 	for (QuicStream stream : ready)
 * 		if (best == null || priorityOf(stream) > priorityOf(best)) best = stream;
 * 	return best;
 * });
 * </pre>
 *
 * Or to see that a voice stream gets some of every packet without ever taking all of one:
 *
 * <pre>
 * connection.setSendScheduler((c, ready, datagramWaiting, budget) -> {
 * 	if (!ready.contains(voice)) return null; // already had its share of this packet, or has nothing to send
 * 	budget.limit(400);
 * 	return voice;
 * });
 * </pre>
 *
 * Or to send nothing while the game is not ready for it to go:
 *
 * <pre>
 * connection.setSendScheduler((c, ready, datagramWaiting, budget) -> {
 * 	if (paused) budget.hold(); // asked again at the next update
 * 	return null;
 * });
 * </pre>
 */
public interface SendScheduler {
	/**
	 * Called before each packet is put together, if anything of the application's could go into it: a stream has data to
	 * send, or a datagram is waiting. It is then called again for the same packet, for as long as it names streams, there
	 * are more to name, and the packet has room, so that one packet can carry something of several streams. A packet holds little more than a
	 * kilobyte, so under load this is called very often: it should be quick, and should not allocate.
	 * @param ready the streams with data waiting that are free to send it, less those already named for this packet. It is
	 *           empty when only a datagram is waiting. The
	 *           list is reused, and must not be kept. When very many streams are ready, only some are listed.
	 *           {@link QuicStream#bufferedBytes()} says how much each has waiting.
	 * @param datagramWaiting whether a datagram is waiting as well
	 * @param budget how much room the packet has left, and the means to give the stream named less than all of it, or
	 *           to keep things back
	 * @return the stream whose data comes next in the packet; or null for the usual order. Null the first time means the
	 *         datagrams that are waiting and then the streams in turn; after a stream has been named, it means the rest of
	 *         the packet goes to the streams not named, in turn.
	 */
	QuicStream next (QuicConnection connection, List<QuicStream> ready, boolean datagramWaiting, SendBudget budget);
}

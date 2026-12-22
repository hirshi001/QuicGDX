package com.hirshi001.quicgdx.engine;

import java.util.List;

/**
 * Decides what a connection sends first when it cannot send everything at once. Without one, datagrams go ahead of
 * streams, and streams take turns.
 * <p>
 * A connection is only limited when its peer or the network is slower than the application: with little to send,
 * everything goes out together and the scheduler is not asked.
 */
public interface EngineSendScheduler {
	/**
	 * Called before each packet is put together, if anything of the application's could go into it: a stream has data to
	 * send, or a datagram is waiting. It is then called again for the same packet, for as long as it names streams, there
	 * are more to name, and the packet has room, so that one packet can carry something of several streams. A packet holds little more than a
	 * kilobyte, so under load this is called very often, and should be quick.
	 * @param ready the streams with data waiting that are free to send it, less those already named for this packet. It is
	 *           empty when only a datagram is waiting. The
	 *           list is reused, and must not be kept. When very many streams are ready, only some are listed.
	 *           {@link EngineStream#bufferedBytes()} says how much each has waiting.
	 * @param datagramWaiting whether a datagram is waiting as well
	 * @param budget how much room the packet has left, and the means to give the stream named less than all of it, or
	 *           to keep things back
	 * @return the stream whose data comes next in the packet; or null for the usual order. Null the first time means the
	 *         datagrams that are waiting and then the streams in turn; after a stream has been named, it means the rest of
	 *         the packet goes to the streams not named, in turn.
	 */
	EngineStream next (EngineConnection connection, List<EngineStream> ready, boolean datagramWaiting, EngineSendBudget budget);
}

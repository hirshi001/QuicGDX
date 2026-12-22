package com.hirshi001.quicgdx.engine;

import java.util.List;

/**
 * Decides what a connection sends first when it cannot send everything at once. Without one, datagrams go ahead of
 * streams, and streams take turns.
 */
public interface EngineSendScheduler {
	/**
	 * Called before each packet is put together, if anything of the application's could go into it: a stream has data to
	 * send, or a datagram is waiting. It is then called again for the same packet, for as long as it names streams, there
	 * are more to name, and the packet has room, so that one packet can carry something of several streams. A packet holds
	 * little more than a kilobyte, so under load this is called very often, and should be quick.
	 * @param ready the streams with data waiting that are free to send it, less those already named for this packet. It is
	 *           empty when only a datagram is waiting. The list is reused, and must not be kept. When very many streams
	 *           are ready, only some are listed.
	 * @param datagramWaiting whether a datagram is waiting as well
	 * @param remaining roughly how many bytes of stream data the packet still has room for
	 * @return what goes into the packet next: {@link EngineSendBudget#of a stream}, {@link EngineSendBudget#hold() nothing}, or
	 *         {@link EngineSendBudget#usual() the usual order}, which null means too
	 */
	EngineSendBudget next (EngineConnection connection, List<EngineStream> ready, boolean datagramWaiting, int remaining);
}

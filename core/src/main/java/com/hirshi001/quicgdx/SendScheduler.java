package com.hirshi001.quicgdx;

import java.util.List;

/**
 * Decides what a connection sends first when it cannot send everything at once. Without one, datagrams go ahead of
 * streams, and streams take turns. It matters only while a connection is held back, by a slow
 * network or a slow peer, and it orders sending only: what arrives is up to the other side. In a browser it is not used.
 *
 * <pre>
 * connection.setSendScheduler((c, ready, datagramWaiting, remaining) -> {
 * 	if (paused) return SendBudget.hold(); // nothing for now; asked again at the next update
 * 	if (datagramWaiting) return SendBudget.usual(); // datagrams first
 * 	return SendBudget.of(400, ready.get(0)); // at most 400 bytes of this stream, then asked again
 * });
 * </pre>
 */
public interface SendScheduler {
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
	 * @return what goes into the packet next: {@link SendBudget#of a stream}, {@link SendBudget#hold() nothing}, or
	 *         {@link SendBudget#usual() the usual order}, which null means too
	 */
	SendBudget next (QuicConnection connection, List<QuicStream> ready, boolean datagramWaiting, int remaining);
}

package com.hirshi001.quicgdx.webtransport;

import java.util.List;

/**
 * Decides what a session sends first when it cannot send everything at once. Without one, datagrams go ahead of
 * streams, and streams take turns. The traffic that keeps the
 * session itself going is not the scheduler's to order, and goes ahead of everything.
 */
public interface WebTransportSendScheduler {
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
	 * @return what goes into the packet next: {@link WebTransportSendBudget#of a stream}, {@link WebTransportSendBudget#hold() nothing}, or
	 *         {@link WebTransportSendBudget#usual() the usual order}, which null means too
	 */
	WebTransportSendBudget next (WebTransportSession session, List<WebTransportStream> ready, boolean datagramWaiting, int remaining);
}

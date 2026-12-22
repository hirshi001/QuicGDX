package com.hirshi001.quicgdx.webtransport;

import java.util.List;

import com.hirshi001.quicgdx.engine.EngineSendBudget;

/**
 * Decides what a session sends first when it cannot send everything at once. Without one, datagrams go ahead of streams,
 * and streams take turns. The traffic that keeps the session itself going is not the scheduler's to order, and goes ahead
 * of everything.
 */
public interface WebTransportSendScheduler {
	/**
	 * Called before each packet is put together, if anything of the application's could go into it: a stream has data to
	 * send, or a datagram is waiting. It is then called again for the same packet, for as long as it names streams, there
	 * are more to name, and the packet has room. Under load this is called very often, and should be quick.
	 * @param ready the streams with data waiting that are free to send it, less those already named for this packet. It is
	 *           empty when only a datagram is waiting. The
	 *           list is reused, and must not be kept.
	 * @param datagramWaiting whether a datagram is waiting as well
	 * @param budget how much room the packet has left, and the means to give the stream named less than all of it, or
	 *           to keep things back
	 * @return the stream whose data comes next in the packet; or null for the usual order. Null the first time means the
	 *         datagrams that are waiting and then the streams in turn; after a stream has been named, it means the rest of
	 *         the packet goes to the streams not named, in turn.
	 */
	WebTransportStream next (WebTransportSession session, List<WebTransportStream> ready, boolean datagramWaiting,
		EngineSendBudget budget);
}

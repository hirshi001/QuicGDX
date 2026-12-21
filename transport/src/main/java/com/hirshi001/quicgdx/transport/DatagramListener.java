package com.hirshi001.quicgdx.transport;

import java.net.SocketAddress;
import java.nio.ByteBuffer;

/** Is handed the datagrams received by a transport in {@link ReceiveMode#LISTENER} mode. */
public interface DatagramListener {
	/**
	 * One datagram, the remaining bytes of {@code packet}, has arrived from a peer.
	 * <p>
	 * This is called on a thread belonging to the transport, not the caller's, and the next datagram is not delivered until it
	 * returns. The buffer belongs to the transport and is only valid during this call.
	 */
	void onDatagram (SocketAddress from, ByteBuffer packet);
}

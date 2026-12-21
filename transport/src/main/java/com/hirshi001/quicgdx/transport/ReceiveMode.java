package com.hirshi001.quicgdx.transport;

/** The one way in which a transport hands over the datagrams it receives, fixed when the transport is created. */
public enum ReceiveMode {
	/** The caller polls with {@link DatagramTransport#receive(java.nio.ByteBuffer)}, one datagram per call. */
	SINGLE,
	/** The caller polls with {@link DatagramTransport#receive(DatagramBatch)}, several datagrams per call. */
	BATCHED,
	/** The transport passes each datagram to a {@link DatagramListener} as it arrives, and is not polled at all. */
	LISTENER
}

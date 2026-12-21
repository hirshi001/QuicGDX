package com.hirshi001.quicgdx.transport;

import java.net.SocketAddress;
import java.nio.ByteBuffer;

/**
 * A fixed set of buffers for sending or receiving several datagrams in one call to a {@link DatagramTransport}. Slot
 * {@code i} is {@code packets[i]} together with {@code addresses[i]}, and the first {@link #count} slots are in use. A batch
 * is meant to be allocated once and reused.
 */
public final class DatagramBatch {
	/** One buffer per slot. For a slot in use, the buffer's remaining bytes are the datagram. */
	public final ByteBuffer[] packets;
	/** For each slot in use, the peer the datagram is for, or came from. */
	public final SocketAddress[] addresses;
	/** The number of slots in use, starting from slot 0. */
	public int count;

	/**
	 * @param capacity the most datagrams the batch can hold
	 * @param packetSize the size of each buffer in bytes, which should be at least the longest datagram expected
	 */
	public DatagramBatch (int capacity, int packetSize) {
		packets = new ByteBuffer[capacity];
		addresses = new SocketAddress[capacity];
		// Direct buffers can be handed to native code and to sockets without copying.
		for (int i = 0; i < capacity; i++)
			packets[i] = ByteBuffer.allocateDirect(packetSize);
	}

	/** The most datagrams the batch can hold. */
	public int capacity () {
		return packets.length;
	}
}

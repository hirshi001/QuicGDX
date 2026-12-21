package com.hirshi001.quicgdx.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;

import org.junit.jupiter.api.Test;

/** Covers what {@link DatagramTransport} does by default, for a transport that only provides the single calls. */
class DatagramTransportTest {
	private static final SocketAddress PEER_A = InetSocketAddress.createUnresolved("a", 1);
	private static final SocketAddress PEER_B = InetSocketAddress.createUnresolved("b", 2);

	/** Hands back whatever is sent to it, in order, as though the peer it was sent to had sent it. */
	private static class Loopback implements DatagramTransport {
		final ArrayDeque<SocketAddress> addresses = new ArrayDeque<>();
		final ArrayDeque<byte[]> packets = new ArrayDeque<>();

		@Override
		public void send (SocketAddress to, ByteBuffer packet) {
			byte[] copy = new byte[packet.remaining()];
			packet.duplicate().get(copy);
			addresses.add(to);
			packets.add(copy);
		}

		@Override
		public SocketAddress receive (ByteBuffer packet) {
			if (packets.isEmpty()) return null;
			byte[] data = packets.remove();
			packet.put(data, 0, Math.min(data.length, packet.remaining()));
			return addresses.remove();
		}

		@Override
		public void dispose () {
		}
	}

	private static void fill (DatagramBatch batch, int slot, SocketAddress to, int... bytes) {
		ByteBuffer packet = batch.packets[slot];
		packet.clear();
		for (int b : bytes)
			packet.put((byte)b);
		packet.flip();
		batch.addresses[slot] = to;
	}

	@Test
	void batchedSendAndReceiveUseTheSingleCalls () {
		Loopback transport = new Loopback();
		DatagramBatch out = new DatagramBatch(4, 16);
		fill(out, 0, PEER_A, 1, 2, 3);
		fill(out, 1, PEER_B, 4);
		out.count = 2;
		transport.send(out);

		DatagramBatch in = new DatagramBatch(4, 16);
		assertEquals(2, transport.receive(in));
		assertEquals(2, in.count);

		assertSame(PEER_A, in.addresses[0]);
		assertEquals(3, in.packets[0].remaining());
		assertEquals(3, in.packets[0].get(2));
		assertSame(PEER_B, in.addresses[1]);
		assertEquals(1, in.packets[1].remaining());
		assertEquals(4, in.packets[1].get(0));
	}

	@Test
	void batchedSendOnlySendsTheSlotsInUse () {
		Loopback transport = new Loopback();
		DatagramBatch out = new DatagramBatch(4, 16);
		fill(out, 0, PEER_A, 1);
		fill(out, 1, PEER_B, 2);
		out.count = 1;
		transport.send(out);

		assertEquals(1, transport.packets.size());
	}

	@Test
	void batchedReceiveStopsWhenTheBatchIsFull () {
		Loopback transport = new Loopback();
		for (int i = 0; i < 3; i++)
			transport.send(PEER_A, ByteBuffer.wrap(new byte[] {(byte)i}));

		DatagramBatch in = new DatagramBatch(2, 16);
		assertEquals(2, transport.receive(in));
		assertEquals(1, transport.receive(in));
		assertEquals(2, in.packets[0].get(0));
		assertEquals(0, transport.receive(in));
		assertEquals(0, in.count);
	}
}

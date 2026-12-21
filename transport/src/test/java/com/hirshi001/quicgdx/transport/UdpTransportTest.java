package com.hirshi001.quicgdx.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.badlogic.gdx.utils.GdxRuntimeException;

/** Sends real datagrams between sockets on the loopback interface. */
@Timeout(10)
class UdpTransportTest {
	private static final InetSocketAddress ANY_LOOPBACK_PORT = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

	private final List<UdpTransport> opened = new ArrayList<>();

	private UdpTransport open (ReceiveMode mode) {
		UdpTransport transport = new UdpTransport(ANY_LOOPBACK_PORT, mode);
		opened.add(transport);
		return transport;
	}

	private UdpTransport open (DatagramListener listener) {
		UdpTransport transport = new UdpTransport(ANY_LOOPBACK_PORT, listener);
		opened.add(transport);
		return transport;
	}

	private static ByteBuffer bytes (int... values) {
		ByteBuffer buffer = ByteBuffer.allocate(values.length);
		for (int value : values)
			buffer.put((byte)value);
		buffer.flip();
		return buffer;
	}

	/** Receiving never blocks, and loopback delivery is fast but not instant, so tests poll for what they expect. */
	private static SocketAddress awaitReceive (UdpTransport transport, ByteBuffer packet) throws InterruptedException {
		while (true) {
			SocketAddress from = transport.receive(packet);
			if (from != null) return from;
			Thread.sleep(1);
		}
	}

	@AfterEach
	void close () {
		for (UdpTransport transport : opened)
			transport.dispose();
	}

	@Test
	void bindsToAFreePort () {
		UdpTransport a = open(ReceiveMode.SINGLE);
		UdpTransport b = open(ReceiveMode.SINGLE);
		assertNotEquals(0, a.localAddress().getPort());
		assertNotEquals(a.localAddress().getPort(), b.localAddress().getPort());
	}

	@Test
	void failsToOpenOnAPortInUse () {
		UdpTransport a = open(ReceiveMode.SINGLE);
		assertThrows(GdxRuntimeException.class, () -> new UdpTransport(a.localAddress(), ReceiveMode.SINGLE));
	}

	@Test
	void singleModeDeliversADatagramWithItsSender () throws Exception {
		UdpTransport a = open(ReceiveMode.SINGLE);
		UdpTransport b = open(ReceiveMode.SINGLE);
		a.send(b.localAddress(), bytes(1, 2, 3));

		ByteBuffer packet = ByteBuffer.allocate(64);
		SocketAddress from = awaitReceive(b, packet);
		packet.flip();

		assertEquals(a.localAddress(), from);
		assertEquals(bytes(1, 2, 3), packet);
	}

	@Test
	void repliesReachTheSender () throws Exception {
		UdpTransport a = open(ReceiveMode.SINGLE);
		UdpTransport b = open(ReceiveMode.SINGLE);
		a.send(b.localAddress(), bytes(1));
		ByteBuffer packet = ByteBuffer.allocate(64);
		SocketAddress from = awaitReceive(b, packet);

		b.send(from, bytes(2));
		packet.clear();
		assertEquals(b.localAddress(), awaitReceive(a, packet));
		packet.flip();
		assertEquals(bytes(2), packet);
	}

	@Test
	void singleModeReturnsNullAndLeavesTheBufferAloneWhenNothingIsWaiting () {
		ByteBuffer packet = ByteBuffer.allocate(64);
		assertNull(open(ReceiveMode.SINGLE).receive(packet));
		assertEquals(0, packet.position());
	}

	@Test
	void singleModeCutsShortADatagramLongerThanTheBuffer () throws Exception {
		UdpTransport a = open(ReceiveMode.SINGLE);
		UdpTransport b = open(ReceiveMode.SINGLE);
		a.send(b.localAddress(), bytes(1, 2, 3, 4, 5));

		ByteBuffer packet = ByteBuffer.allocate(2);
		awaitReceive(b, packet);
		packet.flip();

		assertEquals(bytes(1, 2), packet);
		assertNull(b.receive(ByteBuffer.allocate(64)));
	}

	@Test
	void batchedModeSendsAndReceivesBatches () throws Exception {
		UdpTransport a = open(ReceiveMode.BATCHED);
		UdpTransport b = open(ReceiveMode.BATCHED);
		DatagramBatch out = new DatagramBatch(3, 64);
		for (int i = 0; i < 3; i++) {
			out.packets[i].clear();
			out.packets[i].put((byte)i).flip();
			out.addresses[i] = b.localAddress();
		}
		out.count = 3;
		a.send(out);

		DatagramBatch in = new DatagramBatch(2, 64);
		boolean[] seen = new boolean[3];
		int received = 0;
		while (received < 3) {
			int count = b.receive(in);
			assertEquals(count, in.count);
			for (int i = 0; i < count; i++) {
				assertEquals(a.localAddress(), in.addresses[i]);
				assertEquals(1, in.packets[i].remaining());
				seen[in.packets[i].get(0)] = true;
			}
			received += count;
			if (count == 0) Thread.sleep(1);
		}
		assertTrue(seen[0] && seen[1] && seen[2]);
		assertEquals(0, b.receive(in));
	}

	@Test
	void listenerModeDeliversDatagramsOnItsOwnThread () throws Exception {
		LinkedBlockingQueue<Object[]> delivered = new LinkedBlockingQueue<>();
		UdpTransport a = open(ReceiveMode.SINGLE);
		UdpTransport b = open( (from, packet) -> {
			byte[] copy = new byte[packet.remaining()];
			packet.get(copy);
			delivered.add(new Object[] {from, copy, Thread.currentThread()});
		});

		for (int i = 1; i <= 3; i++) {
			a.send(b.localAddress(), bytes(i, i));
			Object[] datagram = delivered.poll(5, TimeUnit.SECONDS);
			assertEquals(a.localAddress(), datagram[0]);
			assertEquals(bytes(i, i), ByteBuffer.wrap((byte[])datagram[1]));
			assertNotEquals(Thread.currentThread(), datagram[2]);
		}
	}

	@Test
	void listenerModeKeepsDeliveringAfterTheListenerThrows () throws Exception {
		LinkedBlockingQueue<Byte> delivered = new LinkedBlockingQueue<>();
		LinkedBlockingQueue<Throwable> uncaught = new LinkedBlockingQueue<>();
		Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
		Thread.setDefaultUncaughtExceptionHandler( (thread, ex) -> uncaught.add(ex));
		try {
			UdpTransport a = open(ReceiveMode.SINGLE);
			UdpTransport b = open( (from, packet) -> {
				byte value = packet.get();
				if (value == 1) throw new IllegalStateException("cannot handle this one");
				delivered.add(value);
			});

			a.send(b.localAddress(), bytes(1));
			assertEquals("cannot handle this one", uncaught.poll(5, TimeUnit.SECONDS).getMessage());
			a.send(b.localAddress(), bytes(2));
			assertEquals((byte)2, delivered.poll(5, TimeUnit.SECONDS));
		} finally {
			Thread.setDefaultUncaughtExceptionHandler(previous);
		}
	}

	@Test
	void listenerModeCanSend () throws Exception {
		UdpTransport a = open( (from, packet) -> {
		});
		UdpTransport b = open(ReceiveMode.SINGLE);
		a.send(b.localAddress(), bytes(7));

		ByteBuffer packet = ByteBuffer.allocate(64);
		assertEquals(a.localAddress(), awaitReceive(b, packet));
	}

	@Test
	void onlyTheChosenWayOfReceivingWorks () {
		UdpTransport single = open(ReceiveMode.SINGLE);
		UdpTransport batched = open(ReceiveMode.BATCHED);
		UdpTransport listening = open( (from, packet) -> {
		});
		ByteBuffer packet = ByteBuffer.allocate(64);
		DatagramBatch batch = new DatagramBatch(2, 64);

		assertEquals(ReceiveMode.SINGLE, single.receiveMode());
		assertThrows(IllegalStateException.class, () -> single.receive(batch));

		assertEquals(ReceiveMode.BATCHED, batched.receiveMode());
		assertThrows(IllegalStateException.class, () -> batched.receive(packet));

		assertEquals(ReceiveMode.LISTENER, listening.receiveMode());
		assertThrows(IllegalStateException.class, () -> listening.receive(packet));
		assertThrows(IllegalStateException.class, () -> listening.receive(batch));
	}

	@Test
	void listenerModeIsOnlyAvailableWithAListener () {
		assertThrows(IllegalArgumentException.class, () -> new UdpTransport(ANY_LOOPBACK_PORT, ReceiveMode.LISTENER));
		assertThrows(IllegalArgumentException.class, () -> new UdpTransport(ANY_LOOPBACK_PORT, (DatagramListener)null));
	}

	@Test
	void rejectsUseAfterDispose () {
		UdpTransport single = open(ReceiveMode.SINGLE);
		UdpTransport listening = open( (from, packet) -> {
		});
		single.dispose();
		single.dispose();
		listening.dispose();
		listening.dispose();

		assertThrows(IllegalStateException.class, () -> single.send(ANY_LOOPBACK_PORT, bytes(1)));
		assertThrows(IllegalStateException.class, () -> single.receive(ByteBuffer.allocate(64)));
		assertThrows(IllegalStateException.class, () -> listening.send(ANY_LOOPBACK_PORT, bytes(1)));
	}
}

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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.badlogic.gdx.utils.GdxRuntimeException;

/** Sends real datagrams between sockets on the loopback interface. */
@Timeout(10)
class UdpTransportTest {
	private static final InetSocketAddress ANY_LOOPBACK_PORT = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

	private final List<UdpTransport> opened = new ArrayList<>();

	private UdpTransport open () {
		UdpTransport transport = new UdpTransport(ANY_LOOPBACK_PORT);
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
		UdpTransport a = open();
		UdpTransport b = open();
		assertNotEquals(0, a.localAddress().getPort());
		assertNotEquals(a.localAddress().getPort(), b.localAddress().getPort());
	}

	@Test
	void failsToOpenOnAPortInUse () {
		UdpTransport a = open();
		assertThrows(GdxRuntimeException.class, () -> new UdpTransport(a.localAddress()));
	}

	@Test
	void deliversADatagramWithItsSender () throws Exception {
		UdpTransport a = open();
		UdpTransport b = open();
		a.send(b.localAddress(), bytes(1, 2, 3));

		ByteBuffer packet = ByteBuffer.allocate(64);
		SocketAddress from = awaitReceive(b, packet);
		packet.flip();

		assertEquals(a.localAddress(), from);
		assertEquals(bytes(1, 2, 3), packet);
	}

	@Test
	void repliesReachTheSender () throws Exception {
		UdpTransport a = open();
		UdpTransport b = open();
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
	void returnsNullAndLeavesTheBufferAloneWhenNothingIsWaiting () {
		ByteBuffer packet = ByteBuffer.allocate(64);
		assertNull(open().receive(packet));
		assertEquals(0, packet.position());
	}

	@Test
	void cutsShortADatagramLongerThanTheBuffer () throws Exception {
		UdpTransport a = open();
		UdpTransport b = open();
		a.send(b.localAddress(), bytes(1, 2, 3, 4, 5));

		ByteBuffer packet = ByteBuffer.allocate(2);
		awaitReceive(b, packet);
		packet.flip();

		assertEquals(bytes(1, 2), packet);
		assertNull(b.receive(ByteBuffer.allocate(64)));
	}

	@Test
	void sendsAndReceivesBatches () throws Exception {
		UdpTransport a = open();
		UdpTransport b = open();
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
	void aSelectorOfTheCallersSleepsUntilADatagramArrives () throws Exception {
		UdpTransport receiver = open(), sender = open();
		try (java.nio.channels.Selector selector = java.nio.channels.Selector.open()) {
			java.nio.channels.SelectionKey key = receiver.register(selector, "mine");
			assertEquals("mine", key.attachment());
			assertTrue(key.isValid());

			// Nothing has been sent: the wait runs its time out.
			long start = System.nanoTime();
			assertEquals(0, selector.select(50));
			assertTrue(System.nanoTime() - start >= 40_000_000L, "did not wait");

			// A datagram ends the wait, long before the time is up.
			sender.send(receiver.localAddress(), bytes(1, 2, 3));
			start = System.nanoTime();
			assertEquals(1, selector.select(5000));
			assertTrue(System.nanoTime() - start < 2_000_000_000L);
			assertTrue(selector.selectedKeys().contains(key));
			selector.selectedKeys().clear();
			ByteBuffer packet = ByteBuffer.allocate(16);
			assertEquals(sender.localAddress(), receiver.receive(packet));
			assertEquals(3, packet.position());
			assertNull(receiver.receive(packet));

			// So does another thread, which is how a write made elsewhere gets the sleeper up.
			Thread waker = new Thread( () -> {
				try {
					Thread.sleep(50);
				} catch (InterruptedException ignored) {
				}
				selector.wakeup();
			});
			waker.start();
			start = System.nanoTime();
			assertEquals(0, selector.select(5000));
			assertTrue(System.nanoTime() - start < 2_000_000_000L, "was not woken");
			waker.join();

			// Disposing the transport takes it off the selector, which is left open.
			receiver.dispose();
			selector.selectNow();
			assertTrue(!key.isValid());
			assertTrue(selector.isOpen());
			assertThrows(IllegalStateException.class, () -> receiver.register(selector));
		}
	}

	@Test
	void awaitSleepsUntilADatagramAWakeupOrTheTimeIsUp () throws Exception {
		UdpTransport receiver = open(), sender = open();

		long start = System.nanoTime();
		receiver.await(50_000_000L);
		assertTrue(System.nanoTime() - start >= 40_000_000L, "did not wait");

		// Less than can be slept for is not waited for at all, and nor is no time.
		start = System.nanoTime();
		receiver.await(100_000L);
		receiver.await(0);
		receiver.await(-5);
		assertTrue(System.nanoTime() - start < 20_000_000L);

		sender.send(receiver.localAddress(), bytes(9));
		start = System.nanoTime();
		receiver.await(5_000_000_000L);
		assertTrue(System.nanoTime() - start < 2_000_000_000L, "a datagram did not end the wait");
		// It goes on saying so until the datagram is taken.
		receiver.await(5_000_000_000L);
		assertEquals(sender.localAddress(), receiver.receive(ByteBuffer.allocate(16)));

		// A wakeup beforehand ends the next wait at once, and only that one.
		receiver.wakeup();
		start = System.nanoTime();
		receiver.await(5_000_000_000L);
		assertTrue(System.nanoTime() - start < 2_000_000_000L, "an earlier wakeup did not count");
		start = System.nanoTime();
		receiver.await(50_000_000L);
		assertTrue(System.nanoTime() - start >= 40_000_000L, "one wakeup counted twice");

		// One from another thread ends a wait under way, as does disposing.
		for (boolean dispose : new boolean[] {false, true}) {
			Thread other = new Thread( () -> {
				try {
					Thread.sleep(50);
				} catch (InterruptedException ignored) {
				}
				if (dispose)
					receiver.dispose();
				else
					receiver.wakeup();
			});
			other.start();
			start = System.nanoTime();
			receiver.await(Long.MAX_VALUE);
			assertTrue(System.nanoTime() - start < 2_000_000_000L);
			other.join();
		}
		receiver.await(Long.MAX_VALUE);
		receiver.wakeup();
	}

	@Test
	void aLoopRunsWhatLivesOnATransportAndSleepsInBetween () throws Exception {
		UdpTransport transport = open(), sender = open();
		java.util.concurrent.atomic.AtomicInteger updates = new java.util.concurrent.atomic.AtomicInteger();
		java.util.concurrent.LinkedBlockingQueue<Object> seen = new java.util.concurrent.LinkedBlockingQueue<>();
		ByteBuffer packet = ByteBuffer.allocate(16);
		TransportLoop loop = new TransportLoop("test-loop", transport, () -> {
			updates.incrementAndGet();
			packet.clear();
			if (transport.receive(packet) != null) seen.add(packet.get(0));
		}, () -> Long.MAX_VALUE, () -> seen.add("stopped on " + Thread.currentThread().getName()), true);
		loop.start();
		try {
			Thread.sleep(200);
			assertTrue(updates.get() <= 3, "ran " + updates.get() + " times with nothing to do");

			sender.send(transport.localAddress(), bytes(7));
			assertEquals((byte)7, seen.poll(5, java.util.concurrent.TimeUnit.SECONDS));

			assertTrue(loop.execute( () -> seen.add(Thread.currentThread())));
			assertEquals(loop.thread(), seen.poll(5, java.util.concurrent.TimeUnit.SECONDS));
			assertTrue(!loop.inLoop());

			// A task that throws does not end the loop.
			java.util.concurrent.LinkedBlockingQueue<Throwable> uncaught = new java.util.concurrent.LinkedBlockingQueue<>();
			loop.thread().setUncaughtExceptionHandler( (thread, ex) -> uncaught.add(ex));
			loop.execute( () -> {
				throw new IllegalStateException("task");
			});
			assertEquals("task", uncaught.poll(5, java.util.concurrent.TimeUnit.SECONDS).getMessage());
			loop.execute( () -> seen.add("still here"));
			assertEquals("still here", seen.poll(5, java.util.concurrent.TimeUnit.SECONDS));
		} finally {
			loop.stop();
		}
		assertTrue(!loop.thread().isAlive());
		assertEquals("stopped on test-loop", seen.poll());
		assertTrue(!loop.execute( () -> {
		}));
		loop.stop();
		assertNull(seen.poll());
	}

	@Test
	void aSelectorMustBeGiven () {
		assertThrows(IllegalArgumentException.class, () -> open().register(null));
	}

	@Test
	void rejectsUseAfterDispose () {
		UdpTransport single = open();
		single.dispose();
		single.dispose();

		assertThrows(IllegalStateException.class, () -> single.send(ANY_LOOPBACK_PORT, bytes(1)));
		assertThrows(IllegalStateException.class, () -> single.receive(ByteBuffer.allocate(64)));
	}
}

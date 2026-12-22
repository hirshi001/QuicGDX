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

	// --- Receiving batches through native code ---

	private UdpTransport openNative () {
		UdpTransport transport = new UdpTransport(ANY_LOOPBACK_PORT, true);
		opened.add(transport);
		org.junit.jupiter.api.Assumptions.assumeTrue(transport.receivesNatively(), "no native receiving on this system");
		return transport;
	}

	/** Receives batches until this many datagrams have come, giving each as its bytes after its sender. */
	private static List<Object[]> awaitBatches (UdpTransport transport, DatagramBatch batch, int wanted) throws InterruptedException {
		List<Object[]> received = new ArrayList<>();
		while (received.size() < wanted) {
			int count = transport.receive(batch);
			assertEquals(count, batch.count);
			for (int i = 0; i < count; i++) {
				ByteBuffer packet = batch.packets[i];
				assertEquals(0, packet.position());
				byte[] bytes = new byte[packet.remaining()];
				packet.get(bytes);
				received.add(new Object[] {batch.addresses[i], bytes});
			}
			if (count == 0) Thread.sleep(1);
		}
		return received;
	}

	@Test
	void nativeCodeIsUsedByItselfOnlyWhereItTakesABatchInOneCall () {
		int support = com.hirshi001.quicgdx.ngtcp2.NativeUdp.support();
		assertEquals(support == com.hirshi001.quicgdx.ngtcp2.NativeUdp.BATCHED, open().receivesNatively());
		UdpTransport java = new UdpTransport(ANY_LOOPBACK_PORT, false);
		opened.add(java);
		assertTrue(!java.receivesNatively());
		UdpTransport asked = new UdpTransport(ANY_LOOPBACK_PORT, true);
		opened.add(asked);
		assertEquals(support != com.hirshi001.quicgdx.ngtcp2.NativeUdp.NONE, asked.receivesNatively());
	}

	@Test
	void nativeCodeReceivesBatchesWithTheirSendersAndLengths () throws Exception {
		UdpTransport receiver = openNative(), first = open(), second = open();
		DatagramBatch batch = new DatagramBatch(4, 32);
		assertEquals(0, receiver.receive(batch));
		assertEquals(0, batch.count);

		// More than one batch holds, from two senders, each datagram a different length.
		for (int i = 1; i <= 10; i++) {
			int[] values = new int[i];
			java.util.Arrays.fill(values, i);
			(i % 2 == 0 ? first : second).send(receiver.localAddress(), bytes(values));
		}
		List<Object[]> received = awaitBatches(receiver, batch, 10);
		assertEquals(10, received.size());
		boolean[] seen = new boolean[11];
		Object firstAddress = null, secondAddress = null;
		for (Object[] datagram : received) {
			byte[] data = (byte[])datagram[1];
			int value = data[0];
			assertEquals(value, data.length);
			for (byte b : data)
				assertEquals(value, b);
			assertTrue(!seen[value], "datagram " + value + " came twice");
			seen[value] = true;
			UdpTransport sender = value % 2 == 0 ? first : second;
			assertEquals(sender.localAddress(), datagram[0]);
			// One address for a sender, however many datagrams it sends.
			if (value % 2 == 0) {
				if (firstAddress == null) firstAddress = datagram[0];
				org.junit.jupiter.api.Assertions.assertSame(firstAddress, datagram[0]);
			} else {
				if (secondAddress == null) secondAddress = datagram[0];
				org.junit.jupiter.api.Assertions.assertSame(secondAddress, datagram[0]);
			}
		}
		assertEquals(0, receiver.receive(batch));

		// The address works to answer with, and the one-at-a-time way of receiving still works beside it.
		receiver.send((SocketAddress)firstAddress, bytes(42));
		ByteBuffer reply = ByteBuffer.allocate(8);
		assertEquals(receiver.localAddress(), awaitReceive(first, reply));
		first.send(receiver.localAddress(), bytes(1, 2, 3));
		ByteBuffer single = ByteBuffer.allocate(8);
		assertEquals(first.localAddress(), awaitReceive(receiver, single));
		assertEquals(3, single.position());

		// A datagram longer than its buffer is cut to the buffer.
		int[] tooLong = new int[40];
		java.util.Arrays.fill(tooLong, 7);
		first.send(receiver.localAddress(), bytes(tooLong));
		assertEquals(32, ((byte[])awaitBatches(receiver, batch, 1).get(0)[1]).length);

		// A batch of more than native code takes at once is filled as far as that.
		DatagramBatch big = new DatagramBatch(100, 16);
		for (int i = 0; i < 80; i++)
			first.send(receiver.localAddress(), bytes(i));
		List<Object[]> many = awaitBatches(receiver, big, 80);
		for (int i = 0; i < 80; i++)
			assertEquals(i, ((byte[])many.get(i)[1])[0]);
	}

	@Test
	void nativeCodeGivesIpv6SendersAsJavaDoes () throws Exception {
		InetSocketAddress anyPort6;
		UdpTransport receiver6, sender6;
		try {
			anyPort6 = new InetSocketAddress(InetAddress.getByName("::1"), 0);
			receiver6 = new UdpTransport(anyPort6, true);
			opened.add(receiver6);
			sender6 = new UdpTransport(anyPort6, false);
			opened.add(sender6);
		} catch (GdxRuntimeException ex) {
			org.junit.jupiter.api.Assumptions.assumeTrue(false, "no IPv6 on this machine");
			return;
		}
		org.junit.jupiter.api.Assumptions.assumeTrue(receiver6.receivesNatively(), "no native receiving on this system");
		sender6.send(receiver6.localAddress(), bytes(6));
		DatagramBatch batch = new DatagramBatch(4, 32);
		Object[] datagram = awaitBatches(receiver6, batch, 1).get(0);
		assertEquals(sender6.localAddress(), datagram[0]);
		assertTrue(((InetSocketAddress)datagram[0]).getAddress() instanceof java.net.Inet6Address);

		// The same datagram through Java gives the same answer.
		receiver6.send(sender6.localAddress(), bytes(9));
		assertEquals(receiver6.localAddress(), awaitBatches(sender6, batch, 1).get(0)[0]);
	}

	@Test
	void aBatchPutTogetherByHandIsReceivedThroughJava () throws Exception {
		UdpTransport receiver = openNative(), sender = open();
		DatagramBatch batch = new DatagramBatch(2, 16);
		// Not a direct buffer, which native code cannot write to.
		batch.packets[0] = ByteBuffer.allocate(16);
		sender.send(receiver.localAddress(), bytes(5, 5));
		Object[] datagram = awaitBatches(receiver, batch, 1).get(0);
		assertEquals(sender.localAddress(), datagram[0]);
		assertEquals(2, ((byte[])datagram[1]).length);
	}

	@Test
	void disposingWhileNativeCodeReceivesIsSafe () throws Exception {
		for (int round = 0; round < 50; round++) {
			UdpTransport receiver = new UdpTransport(ANY_LOOPBACK_PORT, true);
			opened.add(receiver);
			org.junit.jupiter.api.Assumptions.assumeTrue(receiver.receivesNatively(), "no native receiving on this system");
			UdpTransport sender = open();
			java.util.concurrent.atomic.AtomicReference<Throwable> ended = new java.util.concurrent.atomic.AtomicReference<>();
			java.util.concurrent.CountDownLatch running = new java.util.concurrent.CountDownLatch(1);
			Thread thread = new Thread( () -> {
				DatagramBatch batch = new DatagramBatch(8, 64);
				try {
					while (true) {
						receiver.receive(batch);
						running.countDown();
					}
				} catch (Throwable ex) {
					ended.set(ex);
				}
			});
			thread.start();
			running.await();
			for (int i = 0; i < 20; i++)
				sender.send(receiver.localAddress(), bytes(i));
			receiver.dispose();
			thread.join(5000);
			assertTrue(!thread.isAlive());
			assertTrue(ended.get() instanceof IllegalStateException, String.valueOf(ended.get()));
			sender.dispose();
		}
	}

	@Test
	void comparesTheTwoWaysOfReceivingBatches () throws Exception {
		for (boolean natively : new boolean[] {false, true, false, true}) {
			UdpTransport receiver = new UdpTransport(ANY_LOOPBACK_PORT, natively);
			opened.add(receiver);
			if (natively && !receiver.receivesNatively()) continue;
			UdpTransport sender = open();
			DatagramBatch batch = new DatagramBatch(32, 1501);
			ByteBuffer datagram = ByteBuffer.allocateDirect(1200);
			int total = 60_000, received = 0, calls = 0;
			long start = System.nanoTime(), receiving = 0;
			for (int sent = 0; sent < total || received < sent;) {
				// A burst small enough for the socket's buffer to hold, then everything that came of it.
				for (int i = 0; i < 16 && sent < total; i++, sent++) {
					datagram.clear();
					sender.send(receiver.localAddress(), datagram);
				}
				long before = System.nanoTime();
				int count;
				while ((count = receiver.receive(batch)) > 0) {
					received += count;
					calls++;
				}
				receiving += System.nanoTime() - before;
				if (System.nanoTime() - start > 8_000_000_000L) break;
			}
			System.out.println((natively ? "native" : "java  ") + " receive: " + receiving / Math.max(1, received) + " ns per datagram, "
				+ received + " datagrams in " + calls + " calls");
			assertTrue(received > total * 9 / 10, "only " + received + " of " + total + " arrived");
			receiver.dispose();
			sender.dispose();
		}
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

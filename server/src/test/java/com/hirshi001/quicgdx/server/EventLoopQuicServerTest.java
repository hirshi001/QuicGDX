package com.hirshi001.quicgdx.server;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.hirshi001.quicgdx.CloseReason;
import com.hirshi001.quicgdx.ConnectOptions;
import com.hirshi001.quicgdx.ConnectionListener;
import com.hirshi001.quicgdx.QuicConnection;
import com.hirshi001.quicgdx.QuicStream;
import com.hirshi001.quicgdx.StreamListener;
import com.hirshi001.quicgdx.engine.SelfSignedCertificate;

/** A {@link EventLoopQuicServer} serving a client over UDP on this machine, with nothing calling its {@code update()}. */
@Timeout(60)
class EventLoopQuicServerTest {
	private static SelfSignedCertificate certificate;

	private EventLoopQuicServer server;
	private LoopbackClient clientParts;
	private final Set<Thread> serverThreads = ConcurrentHashMap.newKeySet();
	private final AtomicReference<QuicConnection> accepted = new AtomicReference<>();
	private final LinkedBlockingQueue<String> serverEvents = new LinkedBlockingQueue<>();

	@BeforeAll
	static void generateCertificate () {
		certificate = SelfSignedCertificate.generate("localhost", 7);
	}

	@AfterEach
	void dispose () {
		if (clientParts != null) clientParts.dispose();
		if (server != null) server.dispose();
	}

	/** Runs the client, which unlike the server needs it, until the condition holds. */
	private void await (BooleanSupplier condition) {
		long deadline = System.nanoTime() + 30_000_000_000L;
		while (!condition.getAsBoolean()) {
			clientParts.client.update();
			assertTrue(System.nanoTime() < deadline, "timed out");
			try {
				Thread.sleep(1);
			} catch (InterruptedException ex) {
				throw new AssertionError(ex);
			}
		}
	}

	private ConnectionListener echo () {
		return new ConnectionListener() {
			@Override
			public StreamListener onStreamOpened (QuicConnection c, QuicStream stream) {
				serverThreads.add(Thread.currentThread());
				return new StreamListener() {
					@Override
					public void onData (QuicStream s, byte[] data, int offset, int length) {
						s.write(data, offset, length);
					}

					@Override
					public void onFinished (QuicStream s) {
						s.finish();
					}
				};
			}

			@Override
			public void onClosed (QuicConnection c, CloseReason reason) {
				serverEvents.add("closed on " + Thread.currentThread().getName());
			}
		};
	}

	@Test
	void runsItselfAndSleepsWhenThereIsNothingToDo () throws Exception {
		QuicServerConfig config = new QuicServerConfig(0, certificate.certificatePem, certificate.privateKeyPem);
		config.bindAddress = "127.0.0.1";
		server = EventLoopQuicServer.create(config);
		server.setAcceptor(connection -> {
			serverThreads.add(Thread.currentThread());
			accepted.set(connection);
			return echo();
		});
		assertFalse(server.execute( () -> {
		}), "took a task before it had a thread");
		server.start();
		assertThrows(IllegalStateException.class, () -> server.start());

		clientParts = new LoopbackClient();
		ConnectOptions options = new ConnectOptions("127.0.0.1", server.port());
		options.serverCertificateHashes = new byte[][] {certificate.sha256()};
		byte[] payload = new byte[300_000];
		new Random(9).nextBytes(payload);
		ByteArrayOutputStream reply = new ByteArrayOutputStream();
		boolean[] echoed = {false}, clientClosed = {false};
		byte[][] datagram = {null};
		QuicConnection connection = clientParts.client.connect(options, new ConnectionListener() {
			@Override
			public void onDatagram (QuicConnection c, byte[] data, int offset, int length) {
				datagram[0] = java.util.Arrays.copyOfRange(data, offset, offset + length);
			}

			@Override
			public void onClosed (QuicConnection c, CloseReason reason) {
				clientClosed[0] = true;
			}
		});
		QuicStream stream = connection.openStream(true, new StreamListener() {
			@Override
			public void onData (QuicStream s, byte[] data, int offset, int length) {
				reply.write(data, offset, length);
			}

			@Override
			public void onFinished (QuicStream s) {
				echoed[0] = true;
			}
		});
		stream.write(payload, 0, payload.length);
		stream.finish();
		await( () -> echoed[0]);
		assertArrayEquals(payload, reply.toByteArray());
		await( () -> server.connectionCount() == 1);

		assertEquals(1, serverThreads.size(), "the server's calls came on more than one thread");
		Thread thread = serverThreads.iterator().next();
		assertEquals("QuicGdx-Server-" + server.port(), thread.getName());
		assertNotSame(Thread.currentThread(), thread);

		// With nothing to do, the thread does nothing.
		ThreadMXBean cpu = ManagementFactory.getThreadMXBean();
		long before = cpu.getThreadCpuTime(thread.getId());
		Thread.sleep(1000);
		long used = cpu.getThreadCpuTime(thread.getId()) - before;
		assertTrue(used < 50_000_000L, "an idle server used " + used / 1_000_000 + " ms of a second");

		// A task from this thread, which is not the server's, is run there, and what it sends goes at once.
		long start = System.nanoTime();
		assertTrue(server.execute( () -> {
			serverThreads.add(Thread.currentThread());
			accepted.get().sendDatagram(new byte[] {5}, 0, 1);
		}));
		await( () -> datagram[0] != null);
		assertTrue(System.nanoTime() - start < 2_000_000_000L, "the sleeping server was slow to send");
		assertArrayEquals(new byte[] {5}, datagram[0]);
		assertEquals(1, serverThreads.size());

		// Disposing from here closes the connections on the server's thread, and returns once the thread has stopped.
		server.dispose();
		assertFalse(thread.isAlive());
		assertEquals("closed on " + thread.getName(), serverEvents.poll());
		assertEquals(0, server.connectionCount());
		assertFalse(server.execute( () -> {
		}));
		await( () -> clientClosed[0]);
		server.dispose();
	}

	@Test
	void canBeDisposedFromItsOwnThread () throws Exception {
		QuicServerConfig config = new QuicServerConfig(0, certificate.certificatePem, certificate.privateKeyPem);
		config.bindAddress = "127.0.0.1";
		server = EventLoopQuicServer.create(config);
		// The first client to arrive ends the server, from inside the acceptor.
		server.setAcceptor(connection -> {
			serverThreads.add(Thread.currentThread());
			server.dispose();
			serverEvents.add("still running after dispose returned");
			return echo();
		});
		server.start();
		clientParts = new LoopbackClient();
		ConnectOptions options = new ConnectOptions("127.0.0.1", server.port());
		options.serverCertificateHashes = new byte[][] {certificate.sha256()};
		boolean[] clientClosed = {false};
		clientParts.client.connect(options, new ConnectionListener() {
			@Override
			public void onClosed (QuicConnection c, CloseReason reason) {
				clientClosed[0] = true;
			}
		});
		await( () -> clientClosed[0]);
		Thread thread = serverThreads.iterator().next();
		thread.join(20_000);
		assertFalse(thread.isAlive());
		assertEquals("still running after dispose returned", serverEvents.poll());
		assertEquals("closed on " + thread.getName(), serverEvents.poll());
		// From outside it is then already done.
		server.dispose();
	}

	@Test
	void anUnstartedServerHoldsItsPortAndCanBeDisposed () {
		QuicServerConfig config = new QuicServerConfig(0, certificate.certificatePem, certificate.privateKeyPem);
		config.bindAddress = "127.0.0.1";
		server = EventLoopQuicServer.create(config);
		assertTrue(server.port() > 0);
		server.update();
		server.dispose();
		assertThrows(IllegalStateException.class, () -> server.start());
	}
}

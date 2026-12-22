package com.hirshi001.quicgdx.netty;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import io.netty.bootstrap.Bootstrap;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioDatagramChannel;

import com.hirshi001.quicgdx.CloseReason;
import com.hirshi001.quicgdx.ConnectOptions;
import com.hirshi001.quicgdx.ConnectionListener;
import com.hirshi001.quicgdx.QuicConnection;
import com.hirshi001.quicgdx.QuicStream;
import com.hirshi001.quicgdx.StreamListener;
import com.hirshi001.quicgdx.client.NativeQuicClient;
import com.hirshi001.quicgdx.engine.NativeQuicEngine;
import com.hirshi001.quicgdx.engine.QuicEngineConfig;
import com.hirshi001.quicgdx.engine.SelfSignedCertificate;
import com.hirshi001.quicgdx.server.QuicServerConfig;
import com.hirshi001.quicgdx.transport.ReceiveMode;
import com.hirshi001.quicgdx.transport.UdpTransport;

/** Servers and clients on Netty event loops, over real UDP sockets on this machine. */
@Timeout(30)
class NettyQuicTest {
	private static SelfSignedCertificate certificate;
	private static EventLoopGroup group;

	private NettyQuicServer server;
	private EventLoop serverLoop;
	private NettyQuicClient nettyClient;
	// A client of the ordinary kind, which the test updates.
	private NativeQuicEngine polledEngine;
	private UdpTransport polledTransport;
	private NativeQuicClient polled;

	/** The server's side: echoes, and notes whether it was ever called anywhere but the server's event loop. */
	private final CopyOnWriteArrayList<QuicConnection> accepted = new CopyOnWriteArrayList<>();
	private final AtomicReference<CloseReason> serverSawClose = new AtomicReference<>();
	private final AtomicInteger offLoop = new AtomicInteger();

	@BeforeAll
	static void setUp () {
		certificate = SelfSignedCertificate.generate("localhost", 7);
		group = new NioEventLoopGroup(2);
	}

	@AfterAll
	static void tearDown () {
		group.shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
	}

	@AfterEach
	void dispose () {
		if (nettyClient != null) nettyClient.dispose();
		if (polled != null) {
			polled.dispose();
			polledEngine.dispose();
			polledTransport.dispose();
		}
		if (server != null) server.dispose();
	}

	private void onLoop () {
		if (!serverLoop.inEventLoop()) offLoop.incrementAndGet();
	}

	private QuicServerConfig config () {
		QuicServerConfig config = new QuicServerConfig(0, certificate.certificatePem, certificate.privateKeyPem);
		config.bindAddress = "127.0.0.1";
		return config;
	}

	private void start (QuicServerConfig config) {
		server = NettyQuicServer.create(config, group, NioDatagramChannel.class);
		serverLoop = server.eventLoop();
		server.setAcceptor(connection -> {
			onLoop();
			accepted.add(connection);
			return new ConnectionListener() {
				@Override
				public StreamListener onStreamOpened (QuicConnection c, QuicStream stream) {
					onLoop();
					return new StreamListener() {
						@Override
						public void onData (QuicStream s, byte[] data, int offset, int length) {
							onLoop();
							s.write(data, offset, length);
						}

						@Override
						public void onFinished (QuicStream s) {
							s.finish();
						}
					};
				}

				@Override
				public void onDatagram (QuicConnection c, byte[] data, int offset, int length) {
					onLoop();
					c.sendDatagram(data, offset, length);
				}

				@Override
				public void onClosed (QuicConnection c, CloseReason reason) {
					onLoop();
					serverSawClose.set(reason);
				}
			};
		});
		server.start();
	}

	private ConnectOptions options () {
		ConnectOptions options = new ConnectOptions("127.0.0.1", server.port());
		options.serverCertificateHashes = new byte[][] {certificate.sha256()};
		return options;
	}

	/** One end of a conversation, as its listener saw it. Safe to read from the test's thread. */
	private static class Side implements ConnectionListener {
		final CountDownLatch connected = new CountDownLatch(1);
		final CountDownLatch closed = new CountDownLatch(1);
		final CountDownLatch datagram = new CountDownLatch(1);
		final CountDownLatch replied = new CountDownLatch(1);
		volatile CloseReason closeReason;
		volatile byte[] lastDatagram;
		volatile Thread thread;
		final ByteArrayOutputStream reply = new ByteArrayOutputStream();

		@Override
		public void onConnected (QuicConnection connection) {
			thread = Thread.currentThread();
			connected.countDown();
		}

		@Override
		public void onDatagram (QuicConnection connection, byte[] data, int offset, int length) {
			lastDatagram = java.util.Arrays.copyOfRange(data, offset, offset + length);
			datagram.countDown();
		}

		@Override
		public void onClosed (QuicConnection connection, CloseReason reason) {
			closeReason = reason;
			closed.countDown();
		}

		StreamListener replies () {
			return new StreamListener() {
				@Override
				public void onData (QuicStream stream, byte[] data, int offset, int length) {
					synchronized (reply) {
						reply.write(data, offset, length);
					}
				}

				@Override
				public void onFinished (QuicStream stream) {
					replied.countDown();
				}
			};
		}
	}

	private void startPolledClient () {
		polledEngine = new NativeQuicEngine(new QuicEngineConfig());
		// On the loopback address, or it may be given the very port the server has. See the server module's LoopbackClient.
		polledTransport = new UdpTransport(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), ReceiveMode.SINGLE);
		polled = new NativeQuicClient(polledEngine, polledTransport);
	}

	/** Updates the polled client, which unlike everything on Netty needs it, until the condition holds. */
	private void await (BooleanSupplier condition) {
		long deadline = System.nanoTime() + 15_000_000_000L;
		while (true) {
			polled.update();
			if (condition.getAsBoolean()) return;
			assertTrue(System.nanoTime() < deadline, "timed out");
			try {
				Thread.sleep(1);
			} catch (InterruptedException ex) {
				throw new AssertionError(ex);
			}
		}
	}

	private static void await (CountDownLatch latch) throws InterruptedException {
		assertTrue(latch.await(15, TimeUnit.SECONDS), "timed out");
	}

	private NettyQuicClient startNettyClient () {
		nettyClient = NettyQuicClient.create(new QuicEngineConfig(), new Bootstrap().group(group).channel(NioDatagramChannel.class),
			new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
		return nettyClient;
	}

	@Test
	void aNettyServerServesAnOrdinaryClient () {
		start(config());
		startPolledClient();
		Side side = new Side();
		QuicConnection connection = polled.connect(options(), side);
		byte[] payload = new byte[300_000];
		new Random(5).nextBytes(payload);
		QuicStream stream = connection.openStream(true, side.replies());
		stream.write(payload, 0, payload.length);
		stream.finish();
		await( () -> side.replied.getCount() == 0);
		assertArrayEquals(payload, side.reply.toByteArray());

		connection.sendDatagram(new byte[] {1, 2, 3}, 0, 3);
		await( () -> side.lastDatagram != null);
		assertArrayEquals(new byte[] {1, 2, 3}, side.lastDatagram);

		connection.close(9, "done");
		await( () -> serverSawClose.get() != null);
		assertEquals(9, serverSawClose.get().errorCode);
		assertEquals("done", serverSawClose.get().message);
		assertEquals(0, offLoop.get(), "the server was called off its event loop");
	}

	@Test
	void aNettyClientAndServerNeedNoUpdating () throws Exception {
		start(config());
		NettyQuicClient client = startNettyClient();
		byte[] payload = new byte[300_000];
		new Random(6).nextBytes(payload);
		Side side = new Side() {
			@Override
			public void onConnected (QuicConnection connection) {
				QuicStream stream = connection.openStream(true, replies());
				stream.write(payload, 0, payload.length);
				stream.finish();
				super.onConnected(connection);
			}
		};
		// From this thread, which is not the client's.
		QuicConnection connection = client.connect(options(), side);
		await(side.connected);
		assertTrue(client.eventLoop().inEventLoop(side.thread));
		await(side.replied);
		synchronized (side.reply) {
			assertArrayEquals(payload, side.reply.toByteArray());
		}

		// With the connection quiet, something sent from a task must go out at once, not at the next timer.
		long begin = System.nanoTime();
		client.eventLoop().execute( () -> connection.sendDatagram(new byte[] {7}, 0, 1));
		await(side.datagram);
		assertTrue(System.nanoTime() - begin < 1_000_000_000L, "the datagram waited for a timer");

		// And likewise on the server.
		assertEquals(1, accepted.size());
		server.eventLoop().execute( () -> accepted.get(0).close(4, "enough"));
		await(side.closed);
		assertTrue(side.closeReason.byPeer);
		assertEquals(4, side.closeReason.errorCode);
		assertEquals("enough", side.closeReason.message);
		assertEquals(0, offLoop.get(), "the server was called off its event loop");
		assertEquals(0, (int)server.eventLoop().submit(server::connectionCount).get());
	}

	@Test
	void timersRunWithNothingArriving () {
		QuicServerConfig config = config();
		config.idleTimeoutMillis = 700;
		start(config);
		startPolledClient();
		Side side = new Side();
		polled.connect(options(), side);
		await( () -> side.connected.getCount() == 0 && accepted.size() == 1);
		// The client goes silent. Only the server's own timer can end the connection.
		long begin = System.nanoTime();
		while (serverSawClose.get() == null) {
			assertTrue(System.nanoTime() - begin < 10_000_000_000L, "the server never timed the connection out");
			Thread.onSpinWait();
		}
		assertEquals(CloseReason.Kind.TIMEOUT, serverSawClose.get().kind);
		assertTrue(System.nanoTime() - begin >= 400_000_000L, "timed out too soon");
	}

	@Test
	void disposingTheServerTellsItsClients () throws Exception {
		start(config());
		NettyQuicClient client = startNettyClient();
		Side side = new Side();
		client.connect(options(), side);
		await(side.connected);
		while (accepted.isEmpty())
			Thread.sleep(1);
		NettyQuicServer disposed = server;
		server = null;
		disposed.dispose();
		assertFalse(disposed.channel().isOpen());
		assertNotNull(serverSawClose.get());
		await(side.closed);
		assertTrue(side.closeReason.byPeer);
		assertEquals("server closed", side.closeReason.message);
		assertThrows(IllegalStateException.class, disposed::start);
	}

	@Test
	void disposingTheClientTellsTheServer () throws Exception {
		start(config());
		NettyQuicClient client = startNettyClient();
		Side side = new Side();
		client.connect(options(), side);
		await(side.connected);
		nettyClient = null;
		client.dispose();
		assertFalse(client.channel().isOpen());
		assertNotNull(side.closeReason);
		while (serverSawClose.get() == null)
			Thread.sleep(1);
		assertTrue(serverSawClose.get().byPeer);
		assertThrows(IllegalStateException.class, () -> client.connect(options(), new Side()));
	}

	@Test
	void aServerHoldsItsPortFromCreation () {
		server = NettyQuicServer.create(config(), group, NioDatagramChannel.class);
		assertTrue(server.port() > 0);
		QuicServerConfig taken = config();
		taken.port = server.port();
		assertThrows(RuntimeException.class, () -> NettyQuicServer.create(taken, group, NioDatagramChannel.class));
		assertThrows(IllegalArgumentException.class, () -> NettyQuicServer.create(new QuicServerConfig(), group, NioDatagramChannel.class));
		// One that was never started can be disposed, and updating is always harmless.
		server.update();
	}
}

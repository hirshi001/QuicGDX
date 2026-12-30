package com.hirshi001.quicgdx.server;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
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
import com.hirshi001.quicgdx.client.NativeQuicClient;
import com.hirshi001.quicgdx.Protocol;
import com.hirshi001.quicgdx.engine.EngineTesting;
import com.hirshi001.quicgdx.engine.NativeQuicEngine;
import com.hirshi001.quicgdx.engine.QuicEngineConfig;
import com.hirshi001.quicgdx.engine.SelfSignedCertificate;
import com.hirshi001.quicgdx.transport.UdpTransport;
import com.hirshi001.quicgdx.webtransport.WebTransportSession;
import com.hirshi001.quicgdx.webtransport.WebTransportSessionListener;
import com.hirshi001.quicgdx.webtransport.WebTransportTestClient;

/** A {@link ShardedQuicServer} serving real clients over UDP on this machine, and the rule that sorts its packets. */
@Timeout(60)
class ShardedQuicServerTest {
	private static final int SHARDS = 4;
	private static final int CLIENTS = 16;
	private static SelfSignedCertificate certificate;

	private ShardedQuicServer server;
	private int receiveBatchSize = 32;
	private int datagramPoolSize = 1024;
	private int shardQueueSize = 8192;
	private final List<NativeQuicClient> clients = new ArrayList<>();
	private final List<LoopbackClient> clientParts = new ArrayList<>();

	/** The server's side of every connection, and the threads each was called on. Used from several threads. */
	private final CopyOnWriteArrayList<QuicConnection> accepted = new CopyOnWriteArrayList<>();
	private final ConcurrentHashMap<QuicConnection, Set<Thread>> threads = new ConcurrentHashMap<>();
	private final AtomicInteger closed = new AtomicInteger();

	/** One client's view. Used only by the test's thread. */
	private static class ClientSide implements ConnectionListener {
		boolean connected;
		CloseReason closed;
		final ByteArrayOutputStream reply = new ByteArrayOutputStream();
		boolean replyFinished;
		final List<byte[]> datagrams = new ArrayList<>();

		@Override
		public void onConnected (QuicConnection connection) {
			connected = true;
		}

		@Override
		public void onDatagram (QuicConnection connection, byte[] data, int offset, int length) {
			datagrams.add(java.util.Arrays.copyOfRange(data, offset, offset + length));
		}

		@Override
		public void onClosed (QuicConnection connection, CloseReason reason) {
			closed = reason;
		}

		StreamListener replies () {
			return new StreamListener() {
				@Override
				public void onData (QuicStream stream, byte[] data, int offset, int length) {
					reply.write(data, offset, length);
				}

				@Override
				public void onFinished (QuicStream stream) {
					replyFinished = true;
				}
			};
		}
	}

	private final List<ClientSide> clientSides = new ArrayList<>();
	private final List<QuicConnection> connections = new ArrayList<>();

	@BeforeAll
	static void generateCertificate () {
		certificate = SelfSignedCertificate.generate("localhost", 7);
	}

	@AfterEach
	void dispose () {
		for (LoopbackClient parts : clientParts)
			parts.dispose();
		if (server != null) server.dispose();
	}

	private void seen (QuicConnection connection) {
		threads.computeIfAbsent(connection, c -> ConcurrentHashMap.newKeySet()).add(Thread.currentThread());
	}

	/** Starts a server that echoes streams and datagrams, noting the thread of every call. */
	private void start () {
		ShardedQuicServerConfig config = new ShardedQuicServerConfig(0, certificate.certificatePem, certificate.privateKeyPem);
		config.bindAddress = "127.0.0.1";
		config.receiveBatchSize = receiveBatchSize;
		config.datagramPoolSize = datagramPoolSize;
		config.shardQueueSize = shardQueueSize;
		start(config, SHARDS, new DefaultConnectionIdHandler());
	}

	private void start (QuicServerConfig config, int shardCount, ConnectionIdHandler handler) {
		server = ShardedQuicServer.create(config, shardCount, handler);
		server.setAcceptor(connection -> {
			seen(connection);
			accepted.add(connection);
			return new ConnectionListener() {
				@Override
				public StreamListener onStreamOpened (QuicConnection c, QuicStream stream) {
					seen(c);
					return new StreamListener() {
						@Override
						public void onData (QuicStream s, byte[] data, int offset, int length) {
							seen(c);
							s.write(data, offset, length);
						}

						@Override
						public void onFinished (QuicStream s) {
							seen(c);
							s.finish();
						}
					};
				}

				@Override
				public void onDatagram (QuicConnection c, byte[] data, int offset, int length) {
					seen(c);
					c.sendDatagram(data, offset, length);
				}

				@Override
				public void onClosed (QuicConnection c, CloseReason reason) {
					seen(c);
					closed.incrementAndGet();
				}
			};
		});
		server.start();
	}

	private void connectClients () {
		for (int i = 0; i < CLIENTS; i++) {
			LoopbackClient parts = new LoopbackClient();
			clientParts.add(parts);
			NativeQuicClient client = parts.client;
			clients.add(client);
			ClientSide side = new ClientSide();
			clientSides.add(side);
			ConnectOptions options = new ConnectOptions("127.0.0.1", server.port());
			options.serverCertificateHashes = new byte[][] {certificate.sha256()};
			connections.add(client.connect(options, side));
		}
		// The acceptor hears of a connection just before the server counts it, on another thread than this one.
		await( () -> clientSides.stream().allMatch(side -> side.connected) && accepted.size() == CLIENTS
			&& server.connectionCount() == CLIENTS);
	}

	/** Runs the clients, which unlike the server need it, until the condition holds. */
	private void await (BooleanSupplier condition) {
		long deadline = System.nanoTime() + 30_000_000_000L;
		while (true) {
			for (NativeQuicClient client : clients)
				client.update();
			if (condition.getAsBoolean()) return;
			assertTrue(System.nanoTime() < deadline, () -> "timed out: " + clientSides.stream().filter(side -> side.connected).count()
				+ " of " + clientSides.size() + " clients connected, " + accepted.size() + " accepted, "
				+ clientSides.stream().filter(side -> side.closed != null).count() + " closed, " + server.connectionCount()
				+ " counted, " + server.liveShardCount() + " shards");
			try {
				Thread.sleep(1);
			} catch (InterruptedException ex) {
				throw new AssertionError(ex);
			}
		}
	}

	@Test
	void connectionsAreSpreadOverThreadsAndEachStaysOnItsOwn () {
		start();
		connectClients();
		assertEquals(CLIENTS, server.connectionCount());

		// Enough data that it takes many packets each way, all of which must find the right shard.
		Random random = new Random(3);
		List<byte[]> payloads = new ArrayList<>();
		for (int i = 0; i < CLIENTS; i++) {
			byte[] payload = new byte[200_000];
			random.nextBytes(payload);
			payloads.add(payload);
			QuicStream stream = connections.get(i).openStream(true, clientSides.get(i).replies());
			stream.write(payload, 0, payload.length);
			stream.finish();
		}
		await( () -> clientSides.stream().allMatch(side -> side.replyFinished));
		for (int i = 0; i < CLIENTS; i++)
			assertArrayEquals(payloads.get(i), clientSides.get(i).reply.toByteArray());

		for (int i = 0; i < CLIENTS; i++)
			connections.get(i).sendDatagram(new byte[] {(byte)i}, 0, 1);
		await( () -> clientSides.stream().allMatch(side -> !side.datagrams.isEmpty()));
		for (int i = 0; i < CLIENTS; i++)
			assertArrayEquals(new byte[] {(byte)i}, clientSides.get(i).datagrams.get(0));

		Set<Thread> used = new HashSet<>();
		for (QuicConnection connection : accepted) {
			Set<Thread> mine = threads.get(connection);
			assertEquals(1, mine.size(), "a connection was called on more than one thread");
			used.addAll(mine);
		}
		// Sixteen connections all landing on one shard of four by chance is a one in a billion event.
		assertTrue(used.size() > 1, "every connection was on the same thread");
		assertTrue(used.size() <= SHARDS);
		for (Thread thread : used)
			assertTrue(thread.getName().startsWith("QuicGdx-Shard-"), thread.getName());
	}

	@Test
	void clientsThatKeepSwitchingConnectionIdsStayOnTheirShards () {
		start();
		connectClients();
		Random random = new Random(5);
		int switched = 0;
		for (int round = 0; round < 12; round++) {
			// Every client moves to another of the IDs its shard issued, and must still be found by it.
			for (LoopbackClient parts : clientParts)
				switched += EngineTesting.rotateConnectionIds(parts.engine);
			List<byte[]> payloads = new ArrayList<>();
			List<ClientSide> replies = new ArrayList<>();
			for (int i = 0; i < CLIENTS; i++) {
				byte[] payload = new byte[20_000];
				random.nextBytes(payload);
				payloads.add(payload);
				ClientSide reply = new ClientSide();
				replies.add(reply);
				QuicStream stream = connections.get(i).openStream(true, reply.replies());
				stream.write(payload, 0, payload.length);
				stream.finish();
			}
			await( () -> replies.stream().allMatch(reply -> reply.replyFinished));
			for (int i = 0; i < CLIENTS; i++)
				assertArrayEquals(payloads.get(i), replies.get(i).reply.toByteArray());
		}
		// Now and then a client has no spare ID to switch to yet; most of the time it has.
		assertTrue(switched >= CLIENTS * 8, "switched only " + switched + " times");

		assertEquals(CLIENTS, accepted.size(), "a switch was taken for a new connection");
		assertEquals(CLIENTS, server.connectionCount());
		assertEquals(0, closed.get());
		Set<Thread> used = new HashSet<>();
		for (QuicConnection connection : accepted) {
			assertEquals(1, threads.get(connection).size(), "a connection was called on more than one thread");
			used.addAll(threads.get(connection));
		}
		assertTrue(used.size() > 1, "every connection was on the same thread");
		for (ClientSide side : clientSides)
			assertNull(side.closed);
	}

	@Test
	void datagramsCanBeHandedOverOneAtATime () {
		receiveBatchSize = 1;
		connectionsAreSpreadOverThreadsAndEachStaysOnItsOwn();
	}

	@Test
	void aShortQueueDropsWhatDoesNotFitAndQuicMakesUpForIt () {
		// Shorter than a burst, and shorter than the pool, which is then no longer than it.
		shardQueueSize = 8;
		connectionsAreSpreadOverThreadsAndEachStaysOnItsOwn();
	}

	@Test
	void theSmallestPoolLosesNothing () {
		datagramPoolSize = 1;
		connectionsAreSpreadOverThreadsAndEachStaysOnItsOwn();
	}

	@Test
	void aPoolThatIsNotAPowerOfTwoLosesNothing () {
		datagramPoolSize = 3;
		connectionsAreSpreadOverThreadsAndEachStaysOnItsOwn();
	}

	@Test
	void theSocketsThreadMakesNothingNewForEachDatagram () {
		start();
		connectClients();
		Thread socketThread = null;
		for (Thread thread : Thread.getAllStackTraces().keySet())
			if (thread.getName().equals("QuicGdx-Socket-" + server.port())) socketThread = thread;
		assertNotNull(socketThread);
		com.sun.management.ThreadMXBean memory = (com.sun.management.ThreadMXBean)java.lang.management.ManagementFactory
			.getThreadMXBean();

		long[] perDatagram = new long[2];
		for (int round = 0; round < 2; round++) {
			// The first round fills whatever is kept for reuse; the second is the one that counts.
			for (ClientSide side : clientSides)
				side.datagrams.clear();
			long before = memory.getThreadAllocatedBytes(socketThread.getId());
			int each = 400;
			byte[] datagram = new byte[1000];
			for (int sent = 0; sent < each; sent++) {
				for (QuicConnection connection : connections)
					connection.sendDatagram(datagram, 0, datagram.length);
				int wanted = sent + 1;
				await( () -> clientSides.stream().allMatch(side -> side.datagrams.size() >= wanted));
			}
			perDatagram[round] = (memory.getThreadAllocatedBytes(socketThread.getId()) - before) / ((long)each * CLIENTS);
		}
		// A datagram here is a little over 1,000 bytes, so copying each into an array of its own would show. What is left
		// is the sender's address, which the socket makes anew when the sender is not the one before.
		assertTrue(perDatagram[1] < 500, perDatagram[1] + " bytes were allocated for each datagram");
	}

	@Test
	void tasksRunOnTheConnectionsThread () {
		start();
		connectClients();
		// From this thread, which is none of the server's, send each client a datagram.
		ConcurrentHashMap<QuicConnection, Thread> ranOn = new ConcurrentHashMap<>();
		for (QuicConnection connection : accepted) {
			assertTrue(server.execute(connection, () -> {
				ranOn.put(connection, Thread.currentThread());
				connection.sendDatagram(new byte[] {42}, 0, 1);
			}));
		}
		await( () -> clientSides.stream().allMatch(side -> !side.datagrams.isEmpty()));
		for (QuicConnection connection : accepted)
			assertEquals(threads.get(connection), Set.of(ranOn.get(connection)));

		// A connection that has ended takes no more tasks.
		connections.get(0).close(0, "bye");
		await( () -> closed.get() == 1 && server.connectionCount() == CLIENTS - 1);
		int refused = 0;
		for (QuicConnection connection : accepted)
			if (!server.execute(connection, () -> {
			})) refused++;
		assertEquals(1, refused);
	}

	@Test
	void browsersAreServedToo () {
		start();
		List<byte[]> echoed = new ArrayList<>();
		List<NativeQuicEngine> engines = new ArrayList<>();
		List<UdpTransport> transports = new ArrayList<>();
		List<WebTransportSession> sessions = new ArrayList<>();
		ByteBuffer buffer = ByteBuffer.allocateDirect(65536);
		try {
			// Several, so that it is all but certain they are not all on one shard.
			for (int i = 0; i < 8; i++) {
				NativeQuicEngine engine = new NativeQuicEngine(new QuicEngineConfig());
				engines.add(engine);
				transports.add(new UdpTransport(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0)));
				sessions.add(WebTransportTestClient.connect(engine, new InetSocketAddress(InetAddress.getLoopbackAddress(),
					server.port()), certificate.sha256(), "/game", new WebTransportSessionListener() {
						@Override
						public void onDatagram (WebTransportSession session, byte[] data, int offset, int length) {
							echoed.add(java.util.Arrays.copyOfRange(data, offset, offset + length));
						}
					}));
			}
			boolean[] sent = new boolean[1];
			await( () -> {
				for (int i = 0; i < engines.size(); i++) {
					SocketAddress from;
					while ((from = transports.get(i).receive(buffer.clear())) != null) {
						buffer.flip();
						engines.get(i).receive(from, buffer, System.nanoTime());
					}
					engines.get(i).advance(System.nanoTime(), transports.get(i));
				}
				if (!sent[0] && sessions.stream().allMatch(WebTransportSession::isOpen)) {
					sent[0] = true;
					for (WebTransportSession session : sessions)
						session.sendDatagram(new byte[] {7}, 0, 1);
				}
				return echoed.size() == sessions.size();
			});
			assertEquals(8, accepted.size());
			Set<Thread> used = new HashSet<>();
			for (QuicConnection connection : accepted) {
				assertEquals(Protocol.WEBTRANSPORT, connection.protocol());
				assertEquals(1, threads.get(connection).size());
				used.addAll(threads.get(connection));
			}
			assertTrue(used.size() > 1, "every browser was on the same thread");
		} finally {
			for (NativeQuicEngine engine : engines)
				engine.dispose();
			for (UdpTransport transport : transports)
				transport.dispose();
		}
	}

	@Test
	void disposingTellsEveryClient () {
		start();
		connectClients();
		ShardedQuicServer disposed = server;
		server = null;
		disposed.dispose();
		assertEquals(CLIENTS, closed.get());
		assertEquals(0, disposed.connectionCount());
		await( () -> clientSides.stream().allMatch(side -> side.closed != null));
		for (ClientSide side : clientSides) {
			assertTrue(side.closed.byPeer);
			assertEquals("server closed", side.closed.message);
		}
		assertThrows(IllegalStateException.class, disposed::start);
	}

	@Test
	void anUnstartedServerTakesUpNothingAndCanBeDisposed () {
		QuicServerConfig config = new QuicServerConfig(0, certificate.certificatePem, certificate.privateKeyPem);
		config.bindAddress = "127.0.0.1";
		ShardedQuicServer unstarted = ShardedQuicServer.create(config, 2);
		// No socket, no shards and no threads until it is started.
		assertEquals(0, unstarted.port());
		assertEquals(2, unstarted.shardCount());
		assertEquals(0, unstarted.liveShardCount());
		unstarted.setShardCount(3);
		assertEquals(3, unstarted.shardCount());
		assertEquals(0, unstarted.liveShardCount());
		unstarted.dispose();
		assertThrows(IllegalStateException.class, () -> unstarted.start());

		ShardedQuicServer begun = ShardedQuicServer.create(config, 2);
		begun.start();
		int port = begun.port();
		assertTrue(port > 0);
		assertEquals(2, begun.liveShardCount());
		assertTrue(threadNames().contains("QuicGdx-Socket-" + port));

		// The port is found to be taken when a second server starts, which leaves that one as it was.
		QuicServerConfig taken = new QuicServerConfig(port, certificate.certificatePem, certificate.privateKeyPem);
		taken.bindAddress = "127.0.0.1";
		ShardedQuicServer second = ShardedQuicServer.create(taken, 2);
		assertEquals(port, second.port());
		assertThrows(RuntimeException.class, () -> second.start());
		assertEquals(0, second.liveShardCount());

		// The threads are gone once it is disposed, and then the second can have the port.
		begun.dispose();
		assertFalse(threadNames().contains("QuicGdx-Socket-" + port));
		second.start();
		assertEquals(2, second.liveShardCount());
		second.dispose();

		assertThrows(IllegalArgumentException.class, () -> ShardedQuicServer.create(config, 0));
		ShardedQuicServerConfig badBatch = new ShardedQuicServerConfig(config);
		// A plain configuration is taken too, and checked as far as it goes.
		QuicServerConfig badPacket = new QuicServerConfig(config);
		badBatch.receiveBatchSize = 0;
		ShardedQuicServerConfig badPool = new ShardedQuicServerConfig(config);
		badPool.datagramPoolSize = 0;
		ShardedQuicServerConfig badQueue = new ShardedQuicServerConfig(config);
		badQueue.shardQueueSize = 0;
		assertThrows(IllegalArgumentException.class, () -> ShardedQuicServer.create(badQueue, 2));
		assertThrows(IllegalArgumentException.class, () -> ShardedQuicServer.create(badPool, 2));
		badPacket.maxPacketSize = 1000;
		assertThrows(IllegalArgumentException.class, () -> ShardedQuicServer.create(badBatch, 2));
		assertThrows(IllegalArgumentException.class, () -> ShardedQuicServer.create(badPacket, 2));
		assertThrows(IllegalArgumentException.class, () -> ShardedQuicServer.create(config, 257));
		assertThrows(IllegalArgumentException.class, () -> ShardedQuicServer.create(new QuicServerConfig(), 2));
	}

	private static Set<String> threadNames () {
		Set<String> names = new HashSet<>();
		for (Thread thread : Thread.getAllStackTraces().keySet())
			names.add(thread.getName());
		return names;
	}

	/** Connects more clients, and says which threads the server put them on. */
	private Set<Thread> connectMore (int count) {
		int before = accepted.size();
		for (int i = 0; i < count; i++) {
			LoopbackClient parts = new LoopbackClient();
			clientParts.add(parts);
			NativeQuicClient client = parts.client;
			clients.add(client);
			ClientSide side = new ClientSide();
			clientSides.add(side);
			ConnectOptions options = new ConnectOptions("127.0.0.1", server.port());
			options.serverCertificateHashes = new byte[][] {certificate.sha256()};
			connections.add(client.connect(options, side));
		}
		await( () -> clientSides.stream().allMatch(side -> side.connected) && accepted.size() == before + count);
		Set<Thread> used = new HashSet<>();
		for (QuicConnection connection : accepted.subList(before, before + count))
			used.addAll(threads.get(connection));
		return used;
	}

	/** Has every client that is still connected send a datagram, and waits for each to get it back. */
	private void everyoneStillWorks () {
		List<ClientSide> open = new ArrayList<>();
		for (int i = 0; i < connections.size(); i++) {
			ClientSide side = clientSides.get(i);
			if (side.closed != null) continue;
			side.datagrams.clear();
			assertTrue(connections.get(i).sendDatagram(new byte[] {1}, 0, 1));
			open.add(side);
		}
		await( () -> open.stream().allMatch(side -> !side.datagrams.isEmpty()));
	}

	@Test
	void shardsCanBeAddedWhileRunning () {
		QuicServerConfig config = new QuicServerConfig(0, certificate.certificatePem, certificate.privateKeyPem);
		config.bindAddress = "127.0.0.1";
		start(config, 1, new DefaultConnectionIdHandler());
		assertEquals(1, connectMore(6).size());

		server.setShardCount(4);
		assertEquals(4, server.shardCount());
		assertEquals(4, server.liveShardCount());
		assertTrue(connectMore(16).size() > 1, "the new shards took no connections");
		everyoneStillWorks();
		for (QuicConnection connection : accepted)
			assertEquals(1, threads.get(connection).size());
		assertEquals(22, server.connectionCount());
	}

	@Test
	void shardsCanBeRetiredWhileRunning () {
		start();
		connectClients();
		Set<Thread> before = new HashSet<>();
		for (QuicConnection connection : accepted)
			before.addAll(threads.get(connection));
		assertTrue(before.size() > 1);

		server.setShardCount(1);
		assertEquals(1, server.shardCount());
		// Nobody was disconnected, and everybody new goes to the one shard left.
		everyoneStillWorks();
		Set<Thread> after = connectMore(8);
		assertEquals(1, after.size());
		assertEquals("QuicGdx-Shard-0", after.iterator().next().getName());
		everyoneStillWorks();
		assertTrue(server.liveShardCount() > 1);

		// The retiring shards go once the clients they had have gone.
		for (int i = 0; i < CLIENTS; i++)
			connections.get(i).close(0, "bye");
		await( () -> server.liveShardCount() == 1);
		for (Thread thread : before) {
			if (thread.getName().equals("QuicGdx-Shard-0")) continue;
			await( () -> !thread.isAlive());
		}
		everyoneStillWorks();
		assertEquals(8, server.connectionCount());

		// And shards can be brought back.
		server.setShardCount(3);
		assertEquals(3, server.liveShardCount());
		assertTrue(connectMore(16).size() > 1);
		everyoneStillWorks();

		assertThrows(IllegalArgumentException.class, () -> server.setShardCount(0));
		assertThrows(IllegalArgumentException.class, () -> server.setShardCount(ShardedQuicServer.MAX_SHARDS + 1));
	}

	@Test
	void aRetiringShardIsPutBackToWorkIfTheCountGoesUpAgain () {
		start();
		connectClients();
		server.setShardCount(1);
		server.setShardCount(SHARDS);
		assertEquals(SHARDS, server.liveShardCount());
		assertTrue(connectMore(16).size() > 1);
		everyoneStillWorks();
	}

	@Test
	void theWayConnectionIdsNameShardsCanBeReplaced () {
		// The shard's number in the last byte, and a mark in the one before it.
		AtomicInteger created = new AtomicInteger();
		ConnectionIdHandler handler = new ConnectionIdHandler() {
			@Override
			public void create (int shard, byte[] connectionId) {
				created.incrementAndGet();
				assertEquals(LENGTH, connectionId.length);
				connectionId[LENGTH - 2] = 0x5A;
				connectionId[LENGTH - 1] = (byte)shard;
			}

			@Override
			public int shardOf (ByteBuffer packet, int offset) {
				return packet.get(offset + LENGTH - 2) == 0x5A ? packet.get(offset + LENGTH - 1) & 0xFF : -1;
			}
		};
		QuicServerConfig config = new QuicServerConfig(0, certificate.certificatePem, certificate.privateKeyPem);
		config.bindAddress = "127.0.0.1";
		start(config, SHARDS, handler);
		assertTrue(connectMore(CLIENTS).size() > 1);
		everyoneStillWorks();
		// Each connection needs several IDs over its life.
		assertTrue(created.get() >= CLIENTS, "created " + created.get());
	}

	@Test
	void theDefaultHandlerKnowsItsOwnConnectionIds () {
		DefaultConnectionIdHandler handler = new DefaultConnectionIdHandler();
		Random random = new Random(11);
		for (int shard = 0; shard < 256; shard++) {
			byte[] id = new byte[ConnectionIdHandler.LENGTH];
			random.nextBytes(id);
			byte[] original = id.clone();
			handler.create(shard, id);
			// Where the ID is in the buffer is respected, and the buffer is left as it was.
			ByteBuffer packet = ByteBuffer.allocate(40);
			packet.position(5);
			packet.put(id);
			packet.position(2);
			assertEquals(shard, handler.shardOf(packet, 5));
			assertEquals(2, packet.position());
			// Most of the ID is still random.
			int kept = 0;
			for (int i = 0; i < id.length; i++)
				if (id[i] == original[i]) kept++;
			assertTrue(kept >= 13);
		}
		// IDs it did not make are almost never taken for its own, nor are another handler's.
		DefaultConnectionIdHandler other = new DefaultConnectionIdHandler();
		int mistaken = 0;
		for (int i = 0; i < 20_000; i++) {
			byte[] id = new byte[ConnectionIdHandler.LENGTH];
			random.nextBytes(id);
			if (handler.shardOf(ByteBuffer.wrap(id), 0) != -1) mistaken++;
			other.create(i % 256, id);
			if (handler.shardOf(ByteBuffer.wrap(id), 0) != -1) mistaken++;
		}
		assertTrue(mistaken < 20, "mistaken " + mistaken);
	}
}

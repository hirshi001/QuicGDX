package com.hirshi001.quicgdx.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.hirshi001.quicgdx.ngtcp2.Ngtcp2;
import com.hirshi001.quicgdx.ngtcp2.VersionCid;

/** Runs a client engine against a server engine over {@link TestNetwork}: no sockets, no threads, no real waiting. */
@Timeout(60)
class NativeQuicEngineTest {
	private static SelfSignedCertificate certificate;

	private final TestNetwork network = new TestNetwork();
	private final List<NativeQuicEngine> engines = new ArrayList<>();

	private final QuicEngineConfig serverConfig = new QuicEngineConfig();
	private final QuicEngineConfig clientConfig = new QuicEngineConfig();
	private final EngineConnectOptions options = new EngineConnectOptions("localhost");

	private TestNetwork.Endpoint server;
	private TestNetwork.Endpoint client;
	/** Hears about the one connection the server accepts. */
	private final Recorder serverSide = new Recorder();
	private final Recorder clientSide = new Recorder();
	private int accepted;

	@BeforeAll
	static void generateCertificate () {
		certificate = SelfSignedCertificate.generate("localhost", 7);
	}

	@AfterEach
	void disposeEngines () {
		for (NativeQuicEngine engine : engines)
			engine.dispose();
	}

	private NativeQuicEngine engine (QuicEngineConfig config) {
		NativeQuicEngine engine = new NativeQuicEngine(config);
		engines.add(engine);
		return engine;
	}

	/** Creates both engines from the configs, which tests adjust first. */
	private void start () {
		serverConfig.certificateChainPem = certificate.certificatePem;
		serverConfig.privateKeyPem = certificate.privateKeyPem;
		if (options.serverCertificateHashes == null && clientConfig.trustedCertificates == null)
			options.serverCertificateHashes = new byte[][] {certificate.sha256()};

		NativeQuicEngine serverEngine = engine(serverConfig);
		serverEngine.setAcceptor(connection -> {
			accepted++;
			serverSide.connection = connection;
			serverSide.connected = true;
			return serverSide;
		});
		server = network.attach("server", serverEngine);
		client = network.attach("client", engine(clientConfig));
	}

	private EngineConnection connect () {
		return client.engine.connect(server.address, options, clientSide, network.now);
	}

	/** Starts both engines and brings one connection up. */
	private EngineConnection startConnected () {
		start();
		EngineConnection connection = connect();
		assertTrue(network.runUntil( () -> clientSide.connected && serverSide.connected, 5));
		return connection;
	}

	private static byte[] bytes (String text) {
		return text.getBytes(StandardCharsets.UTF_8);
	}

	private static byte[] randomBytes (int length) {
		byte[] data = new byte[length];
		new Random(length).nextBytes(data);
		return data;
	}

	// --- Packet size ---

	private int longestSent (TestNetwork.Endpoint endpoint) {
		int longest = 0;
		for (byte[] packet : endpoint.sent)
			longest = Math.max(longest, packet.length);
		return longest;
	}

	@Test
	void aPeerSendsNoPacketLongerThanItIsToldItMay () {
		// Left alone, packets grow past the 1200 bytes every path must carry once the path is found to take more.
		EngineConnection connection = startConnected();
		EngineStream stream = connection.openStream(false, null);
		byte[] payload = randomBytes(400_000);
		stream.write(payload, 0, payload.length);
		stream.finish();
		assertTrue(network.runUntil( () -> !serverSide.streams.isEmpty() && serverSide.streams.get(0).finished, 60));
		assertTrue(longestSent(client) > 1200, "the longest was " + longestSent(client));
		assertTrue(longestSent(client) <= 1500);
	}

	@Test
	void aSmallerLimitOnPacketSizeIsKeptTo () {
		serverConfig.maxPacketSize = 1200;
		EngineConnection connection = startConnected();
		EngineStream stream = connection.openStream(false, null);
		byte[] payload = randomBytes(400_000);
		stream.write(payload, 0, payload.length);
		stream.finish();
		assertTrue(network.runUntil( () -> !serverSide.streams.isEmpty() && serverSide.streams.get(0).finished, 60));
		assertArrayEquals(payload, serverSide.streams.get(0).data.toByteArray());
		assertEquals(1200, longestSent(client));

		// What is longer than the limit is dropped unread, and does no harm.
		byte[] tooLong = new byte[1201];
		System.arraycopy(client.sent.get(client.sent.size() - 1), 0, tooLong, 0, 20);
		int sentBefore = server.sent.size();
		server.engine.receive(client.address, ByteBuffer.wrap(tooLong), network.now);
		network.settle();
		assertNull(serverSide.closed);
		assertEquals(1, ((NativeQuicEngine)server.engine).connectionCount());

		QuicEngineConfig tooSmall = new QuicEngineConfig(), tooBig = new QuicEngineConfig();
		tooSmall.maxPacketSize = 1199;
		tooBig.maxPacketSize = 65528;
		assertThrows(IllegalArgumentException.class, () -> new NativeQuicEngine(tooSmall));
		assertThrows(IllegalArgumentException.class, () -> new NativeQuicEngine(tooBig));
	}

	// --- Connection IDs ---

	/** Where a packet with a short header says it is going. */
	private static String destinationOf (byte[] packet) {
		return java.util.Arrays.toString(java.util.Arrays.copyOfRange(packet, 1, 17));
	}

	private String lastDestination () {
		for (int i = client.sent.size() - 1; i >= 0; i--)
			if ((client.sent.get(i)[0] & 0x80) == 0) return destinationOf(client.sent.get(i));
		throw new AssertionError("the client sent no packet with a short header");
	}

	@Test
	void aClientCanSwitchConnectionIdsAsOftenAsItLikes () {
		EngineConnection connection = startConnected();
		NativeQuicEngine clientEngine = (NativeQuicEngine)client.engine, serverEngine = (NativeQuicEngine)server.engine;
		NativeEngineConnection clientConnection = (NativeEngineConnection)connection;
		NativeEngineConnection serverConnection = (NativeEngineConnection)serverSide.connection;
		serverSide.echoStreams = true;
		network.settle();
		int routesAtRest = serverEngine.routeCount();

		java.util.Set<String> used = new java.util.HashSet<>();
		used.add(lastDestination());
		byte[] retired = null;
		int switched = 0;
		for (int round = 0; round < 40; round++) {
			String before = lastDestination();
			// As hard as it can: the server hands out one spare at a time, so most of these find none to switch to.
			boolean done = false;
			for (int attempt = 0; attempt < 5; attempt++)
				done |= clientEngine.rotateConnectionId(clientConnection);
			byte[] payload = randomBytes(20_000 + round);
			Recorder.StreamRecord reply = new Recorder.StreamRecord();
			EngineStream stream = connection.openStream(true, reply);
			stream.write(payload, 0, payload.length);
			stream.finish();
			assertTrue(network.runUntil( () -> reply.finished, 30), "nothing came back after switch " + round);
			assertArrayEquals(payload, reply.data.toByteArray());
			network.settle();
			if (done) {
				switched++;
				org.junit.jupiter.api.Assertions.assertNotEquals(before, lastDestination(), "the client went on using the same Connection ID");
				assertTrue(used.add(lastDestination()), "a Connection ID was used twice");
				if (retired == null) {
					for (byte[] packet : client.sent)
						if ((packet[0] & 0x80) == 0 && destinationOf(packet).equals(before)) retired = packet;
				}
			}
			// The server forgets each ID given up and issues one in its place, so nothing piles up.
			assertEquals(routesAtRest, serverEngine.routeCount());
			assertEquals(routesAtRest, serverConnection.connectionIds.size());
		}
		assertTrue(switched >= 20, "switched only " + switched + " times");
		assertEquals(1, accepted);
		assertEquals(1, serverEngine.connectionCount());
		assertNull(clientSide.closed);
		assertNull(serverSide.closed);

		// A packet for an ID that was given up leads nowhere, and starts nothing.
		assertNotNull(retired);
		int sentBefore = server.sent.size();
		serverEngine.receive(client.address, ByteBuffer.wrap(retired), network.now);
		network.settle();
		assertEquals(1, serverEngine.connectionCount());
		assertEquals(routesAtRest, serverEngine.routeCount());
		assertTrue(server.sent.size() - sentBefore <= 1, "the server answered a packet for no connection more than once");
		assertNull(serverSide.closed);
	}

	// --- Connecting ---

	@Test
	void connectsToAServerKnownByItsCertificateHash () {
		EngineConnection connection = startConnected();

		assertTrue(connection.isConnected());
		assertSame(connection, clientSide.connection);
		assertTrue(serverSide.connection.isConnected());
		assertEquals(1, accepted);
		assertEquals("quicgdx", connection.applicationProtocol());
		assertEquals("quicgdx", serverSide.connection.applicationProtocol());
		assertNull(clientSide.closed);
	}

	@Test
	void connectsToAServerSignedByATrustedAuthority () {
		clientConfig.trustedCertificates = new byte[][] {certificate.certificateDer()};
		start();
		connect();

		assertTrue(network.runUntil( () -> clientSide.connected && serverSide.connected, 5));
	}

	@Test
	void refusesACertificateForAnotherHost () {
		clientConfig.trustedCertificates = new byte[][] {certificate.certificateDer()};
		options.host = "elsewhere.example";
		start();
		connect();

		assertTrue(network.runUntil( () -> clientSide.closed != null, 15));
		assertEquals(EngineCloseReason.Kind.CONNECT_FAILED, clientSide.closed.kind);
		assertFalse(clientSide.connected);
		assertEquals(0, accepted);
	}

	@Test
	void refusesACertificateWithTheWrongHash () {
		options.serverCertificateHashes = new byte[][] {new byte[32]};
		start();
		EngineConnection connection = connect();

		assertTrue(network.runUntil( () -> clientSide.closed != null, 15));
		assertEquals(EngineCloseReason.Kind.CONNECT_FAILED, clientSide.closed.kind);
		assertFalse(clientSide.closed.byPeer);
		assertFalse(connection.isConnected());
		assertEquals(0, accepted);
	}

	@Test
	void refusesAServerThatDoesNotSpeakTheApplicationProtocol () {
		serverConfig.applicationProtocols = new String[] {"something-else"};
		start();
		connect();

		assertTrue(network.runUntil( () -> clientSide.closed != null, 15));
		assertEquals(EngineCloseReason.Kind.CONNECT_FAILED, clientSide.closed.kind);
		assertTrue(clientSide.closed.byPeer);
		assertEquals(0, accepted);
	}

	@Test
	void givesUpOnAServerThatNeverAnswers () {
		clientConfig.handshakeTimeoutMillis = 3_000;
		start();
		client.engine.connect(new TestNetwork.Address("nobody"), options, clientSide, network.now);

		long started = network.now;
		assertTrue(network.runUntil( () -> clientSide.closed != null, 15));
		assertEquals(EngineCloseReason.Kind.CONNECT_FAILED, clientSide.closed.kind);
		assertEquals(3.0, (network.now - started) / 1e9, 0.5);
	}

	@Test
	void anEngineWithoutACertificateIgnoresIncomingConnections () {
		NativeQuicEngine first = engine(new QuicEngineConfig());
		first.setAcceptor(connection -> serverSide);
		server = network.attach("server", first);
		client = network.attach("client", engine(clientConfig));
		clientConfig.handshakeTimeoutMillis = 2_000;
		options.serverCertificateHashes = new byte[][] {certificate.sha256()};
		connect();

		assertTrue(network.runUntil( () -> clientSide.closed != null, 15));
		assertEquals(EngineCloseReason.Kind.CONNECT_FAILED, clientSide.closed.kind);
	}

	@Test
	void theAcceptorCanRefuseAConnection () {
		start();
		((NativeQuicEngine)server.engine).setAcceptor(connection -> null);
		connect();

		assertTrue(network.runUntil( () -> clientSide.closed != null, 15));
		assertTrue(clientSide.closed.byPeer);
		assertEquals(EngineCloseReason.Kind.APPLICATION, clientSide.closed.kind);
	}

	// --- Streams ---

	@Test
	void echoesOverABidirectionalStreamOpenedBeforeTheHandshakeEnds () {
		start();
		serverSide.echoStreams = true;
		EngineConnection connection = connect();
		Recorder.StreamRecord reply = new Recorder.StreamRecord();
		EngineStream stream = connection.openStream(true, reply);
		stream.write(bytes("hello, "), 0, 7);
		stream.write(bytes("server"), 0, 6);
		stream.finish();
		assertEquals(13, stream.bufferedBytes());

		assertTrue(network.runUntil( () -> reply.finished, 5));
		assertEquals("hello, server", new String(reply.data.toByteArray(), StandardCharsets.UTF_8));
		assertEquals(0, stream.bufferedBytes());

		Recorder.StreamRecord seenByServer = serverSide.streams.get(0);
		assertTrue(seenByServer.finished);
		assertTrue(seenByServer.stream.isBidirectional());
		assertFalse(seenByServer.stream.isLocal());
		assertTrue(stream.isLocal());
		assertSame(connection, stream.connection());
	}

	@Test
	void theServerCanOpenAOneWayStream () {
		startConnected();
		EngineStream stream = serverSide.connection.openStream(false, null);
		stream.write(bytes("news"), 0, 4);
		stream.finish();

		assertTrue(network.runUntil( () -> !clientSide.streams.isEmpty() && clientSide.streams.get(0).finished, 5));
		Recorder.StreamRecord received = clientSide.streams.get(0);
		assertEquals("news", new String(received.data.toByteArray(), StandardCharsets.UTF_8));
		assertFalse(received.stream.isBidirectional());
		assertThrows(IllegalStateException.class, () -> received.stream.write(bytes("x"), 0, 1));
	}

	@Test
	void transfersMoreThanFlowControlAllowsAtOnce () {
		EngineConnection connection = startConnected();
		byte[] payload = randomBytes(3 * 1024 * 1024);
		EngineStream stream = connection.openStream(false, null);
		stream.write(payload, 0, payload.length);
		stream.finish();

		assertTrue(network.runUntil( () -> !serverSide.streams.isEmpty() && serverSide.streams.get(0).finished, 60));
		assertArrayEquals(payload, serverSide.streams.get(0).data.toByteArray());
	}

	@Test
	void deliversEverythingDespitePacketLoss () {
		EngineConnection connection = startConnected();
		network.lossRate = 0.05;
		serverSide.echoStreams = true;
		byte[] payload = randomBytes(200 * 1024);
		Recorder.StreamRecord reply = new Recorder.StreamRecord();
		EngineStream stream = connection.openStream(true, reply);
		stream.write(payload, 0, payload.length);
		stream.finish();

		assertTrue(network.runUntil( () -> reply.finished, 120));
		assertArrayEquals(payload, reply.data.toByteArray());
	}

	@Test
	void opensMoreStreamsThanThePeerAllowsAtOnce () {
		serverConfig.maxStreams = 3;
		EngineConnection connection = startConnected();
		serverSide.echoStreams = true;
		List<Recorder.StreamRecord> replies = new ArrayList<>();
		for (int i = 0; i < 20; i++) {
			Recorder.StreamRecord reply = new Recorder.StreamRecord();
			replies.add(reply);
			EngineStream stream = connection.openStream(true, reply);
			stream.write(new byte[] {(byte)i}, 0, 1);
			stream.finish();
		}

		assertTrue(network.runUntil( () -> replies.stream().allMatch(reply -> reply.finished), 10));
		for (int i = 0; i < 20; i++)
			assertArrayEquals(new byte[] {(byte)i}, replies.get(i).data.toByteArray());
		assertEquals(20, serverSide.streams.size());
	}

	@Test
	void resettingAStreamTellsThePeer () {
		EngineConnection connection = startConnected();
		EngineStream stream = connection.openStream(true, new Recorder.StreamRecord());
		stream.write(bytes("partial"), 0, 7);
		assertTrue(network.runUntil( () -> !serverSide.streams.isEmpty(), 5));

		stream.reset(9);
		assertTrue(network.runUntil( () -> serverSide.streams.get(0).resetCode != null, 5));
		assertEquals(9L, serverSide.streams.get(0).resetCode.longValue());
		assertThrows(IllegalStateException.class, () -> stream.write(bytes("x"), 0, 1));
	}

	@Test
	void stoppingReadingTellsThePeerToStopSending () {
		EngineConnection connection = startConnected();
		Recorder.StreamRecord mine = new Recorder.StreamRecord();
		EngineStream stream = connection.openStream(true, mine);
		stream.write(bytes("first"), 0, 5);
		assertTrue(network.runUntil( () -> !serverSide.streams.isEmpty(), 5));

		serverSide.streams.get(0).stream.stopReading(7);
		assertTrue(network.runUntil( () -> mine.stoppedCode != null, 5));
		assertEquals(7L, mine.stoppedCode.longValue());
		// Further writes go nowhere, quietly.
		stream.write(bytes("more"), 0, 4);
		network.settle();
		assertEquals("first", new String(serverSide.streams.get(0).data.toByteArray(), StandardCharsets.UTF_8));
	}

	@Test
	void aRefusedStreamIsStoppedAndReset () {
		EngineConnection connection = startConnected();
		serverSide.refuseStreams = true;
		Recorder.StreamRecord mine = new Recorder.StreamRecord();
		EngineStream stream = connection.openStream(true, mine);
		stream.write(bytes("anyone?"), 0, 7);

		assertTrue(network.runUntil( () -> mine.stoppedCode != null && mine.resetCode != null, 5));
		assertTrue(serverSide.streams.isEmpty());
	}

	// --- Datagrams ---

	/** What the server saw of streams told apart by the first byte of what each carries. */
	private static class Arrivals implements EngineConnectionListener {
		final int[] received = new int[256];
		/** The order streams finished in, and how much of every stream had arrived when each did. */
		final List<Integer> finished = new ArrayList<>();
		final List<int[]> receivedAtFinish = new ArrayList<>();
		/** How much stream data had arrived when the first datagram did, or -1 if none has. */
		int streamBytesBeforeDatagram = -1;
		int total;

		@Override
		public EngineStreamListener onStreamOpened (EngineConnection connection, EngineStream stream) {
			return new EngineStreamListener() {
				int tag = -1;

				@Override
				public void onData (EngineStream s, byte[] data, int offset, int length) {
					if (tag < 0) tag = data[offset];
					received[tag] += length;
					total += length;
				}

				@Override
				public void onFinished (EngineStream s) {
					finished.add(tag);
					receivedAtFinish.add(received.clone());
				}
			};
		}

		@Override
		public void onDatagram (EngineConnection connection, byte[] data, int offset, int length) {
			if (streamBytesBeforeDatagram < 0) streamBytesBeforeDatagram = total;
		}
	}

	/** Brings a connection up whose server side notes what arrives when. */
	private EngineConnection startConnected (Arrivals arrivals) {
		serverConfig.certificateChainPem = certificate.certificatePem;
		serverConfig.privateKeyPem = certificate.privateKeyPem;
		options.serverCertificateHashes = new byte[][] {certificate.sha256()};
		NativeQuicEngine serverEngine = engine(serverConfig);
		serverEngine.setAcceptor(connection -> arrivals);
		server = network.attach("server", serverEngine);
		client = network.attach("client", engine(clientConfig));
		EngineConnection connection = connect();
		assertTrue(network.runUntil( () -> clientSide.connected, 5));
		return connection;
	}

	/** Opens three streams and writes the same amount to each at once. Each stream's user object is its number. */
	private void writeThreeStreams (EngineConnection connection, int length) {
		for (int tag = 0; tag < 3; tag++) {
			byte[] payload = new byte[length];
			java.util.Arrays.fill(payload, (byte)tag);
			EngineStream stream = connection.openStream(false, null);
			stream.setUserObject(tag);
			stream.write(payload, 0, length);
			stream.finish();
		}
	}

	@Test
	void streamsTakeTurnsWhenNothingSaysOtherwise () {
		Arrivals arrivals = new Arrivals();
		EngineConnection connection = startConnected(arrivals);
		writeThreeStreams(connection, 300_000);
		assertTrue(network.runUntil( () -> arrivals.finished.size() == 3, 60));
		// When the first stream was done, the others were nearly done too.
		int[] atFirst = arrivals.receivedAtFinish.get(0);
		for (int tag = 0; tag < 3; tag++)
			assertTrue(atFirst[tag] > 250_000, "stream " + tag + " had only " + atFirst[tag]);
	}

	@Test
	void aSchedulerDecidesWhichStreamIsSentFirst () {
		Arrivals arrivals = new Arrivals();
		EngineConnection connection = startConnected(arrivals);
		int[] asked = {0};
		// The highest number first.
		connection.setSendScheduler( (c, ready, datagramWaiting, remaining) -> {
			asked[0]++;
			assertSame(connection, c);
			assertFalse(ready.isEmpty(), "asked with nothing to choose from");
			EngineStream best = ready.get(0);
			for (EngineStream stream : ready)
				if ((Integer)stream.getUserObject() > (Integer)best.getUserObject()) best = stream;
			return EngineSendBudget.of(best);
		});
		writeThreeStreams(connection, 300_000);
		assertTrue(network.runUntil( () -> arrivals.finished.size() == 3, 60));
		assertEquals(java.util.Arrays.asList(2, 1, 0), arrivals.finished);
		// Each stream was all but done before the next got anything to speak of.
		int[] atFirst = arrivals.receivedAtFinish.get(0);
		assertEquals(300_000, atFirst[2]);
		assertTrue(atFirst[1] < 30_000, "stream 1 already had " + atFirst[1]);
		assertTrue(atFirst[0] < 30_000, "stream 0 already had " + atFirst[0]);
		int[] atSecond = arrivals.receivedAtFinish.get(1);
		assertTrue(atSecond[0] < 30_000, "stream 0 already had " + atSecond[0]);
		assertTrue(asked[0] > 100, "asked only " + asked[0] + " times");
		for (int tag = 0; tag < 3; tag++)
			assertEquals(300_000, arrivals.received[tag]);

		// With the scheduler taken away, the turns come back.
		connection.setSendScheduler(null);
		int before = asked[0];
		Arrivals fresh = arrivals;
		fresh.finished.clear();
		fresh.receivedAtFinish.clear();
		java.util.Arrays.fill(fresh.received, 0);
		writeThreeStreams(connection, 300_000);
		assertTrue(network.runUntil( () -> fresh.finished.size() == 3, 60));
		assertEquals(before, asked[0]);
		for (int tag = 0; tag < 3; tag++)
			assertTrue(fresh.receivedAtFinish.get(0)[tag] > 250_000);
	}

	@Test
	void aSchedulerCanShareEachPacketOutByTheByte () {
		Arrivals arrivals = new Arrivals();
		EngineConnection connection = startConnected(arrivals);
		// Of every packet: 600 bytes of stream 2, then 300 of stream 1, and what is left to whoever's turn it is, which
		// with those two spoken for is stream 0.
		List<Integer> rooms = new ArrayList<>();
		int[] asks = {0};
		connection.setSendScheduler( (c, ready, datagramWaiting, remaining) -> {
			asks[0]++;
			EngineStream wanted = null;
			for (EngineStream stream : ready) {
				int tag = (Integer)stream.getUserObject();
				if (tag == 2 || (tag == 1 && wanted == null)) wanted = stream;
			}
			if (wanted == null) return EngineSendBudget.usual();
			if (rooms.size() < 2) rooms.add(remaining);
			return EngineSendBudget.of((Integer)wanted.getUserObject() == 2 ? 600 : 300, wanted);
		});
		writeThreeStreams(connection, 300_000);
		assertTrue(network.runUntil( () -> arrivals.finished.size() == 3, 60));
		for (int tag = 0; tag < 3; tag++)
			assertEquals(300_000, arrivals.received[tag]);

		// Stream 2 finished first, having had twice what stream 1 had, and stream 0 had the remainder.
		assertEquals(2, (int)arrivals.finished.get(0));
		int[] atFirst = arrivals.receivedAtFinish.get(0);
		assertTrue(atFirst[1] > 135_000 && atFirst[1] < 165_000, "stream 1 had " + atFirst[1]);
		// What is left of a packet after those 900 bytes depends on how large the path lets packets be.
		assertTrue(atFirst[0] > 30_000 && atFirst[0] < 295_000, "stream 0 had " + atFirst[0]);
		// The room it was told of went down by what it had asked for.
		assertTrue(rooms.get(0) >= 1000 && rooms.get(0) <= 1500, "room " + rooms.get(0));
		assertEquals(rooms.get(0) - 608, (int)rooms.get(1));
		assertTrue(asks[0] > 500, "asked only " + asks[0] + " times");

		connection.setSendScheduler( (c, ready, datagramWaiting, remaining) -> {
			assertThrows(IllegalArgumentException.class, () -> EngineSendBudget.of(0, ready.get(0)));
			assertThrows(IllegalArgumentException.class, () -> EngineSendBudget.of(null));
			// The same answer each time for a stream, so that nothing is made for every packet.
			assertSame(EngineSendBudget.of(ready.get(0)), EngineSendBudget.of(5, ready.get(0)));
			assertSame(EngineSendBudget.hold(), EngineSendBudget.usual().thenHold());
			return null;
		});
		arrivals.finished.clear();
		writeThreeStreams(connection, 50_000);
		assertTrue(network.runUntil( () -> arrivals.finished.size() == 3, 60));
	}

	@Test
	void aSchedulerDecidesWhetherDatagramsWaitForStreams () {
		// Usually a datagram goes ahead of stream data already waiting.
		Arrivals arrivals = new Arrivals();
		EngineConnection connection = startConnected(arrivals);
		writeThreeStreams(connection, 200_000);
		assertTrue(connection.sendDatagram(bytes("now"), 0, 3));
		assertTrue(network.runUntil( () -> arrivals.finished.size() == 3 && arrivals.streamBytesBeforeDatagram >= 0, 60));
		assertTrue(arrivals.streamBytesBeforeDatagram < 20_000, "the datagram waited for " + arrivals.streamBytesBeforeDatagram);

		// A scheduler that always names a stream makes datagrams wait until no stream has anything left.
		boolean[] sawDatagramWaiting = {false};
		connection.setSendScheduler( (c, ready, datagramWaiting, remaining) -> {
			sawDatagramWaiting[0] |= datagramWaiting;
			// With only the datagram left, there is no stream to name, and it goes.
			return ready.isEmpty() ? null : EngineSendBudget.of(ready.get(0));
		});
		arrivals.finished.clear();
		arrivals.streamBytesBeforeDatagram = -1;
		arrivals.total = 0;
		writeThreeStreams(connection, 200_000);
		assertTrue(connection.sendDatagram(bytes("later"), 0, 5));
		assertTrue(network.runUntil( () -> arrivals.finished.size() == 3 && arrivals.streamBytesBeforeDatagram >= 0, 60));
		assertTrue(sawDatagramWaiting[0]);
		assertTrue(arrivals.streamBytesBeforeDatagram > 550_000, "the datagram waited only for " + arrivals.streamBytesBeforeDatagram);
	}

	@Test
	void aSchedulerCanKeepEverythingBack () {
		Arrivals arrivals = new Arrivals();
		EngineConnection connection = startConnected(arrivals);
		network.settle();
		boolean[] paused = {true};
		int[] asks = {0}, alone = {0}, empty = {0};
		connection.setSendScheduler( (c, ready, datagramWaiting, remaining) -> {
			asks[0]++;
			if (ready.size() == 1 && !datagramWaiting) alone[0]++;
			if (ready.isEmpty()) empty[0]++;
			return paused[0] ? EngineSendBudget.hold() : EngineSendBudget.usual();
		});

		// A datagram on its own is asked about, and kept back.
		assertTrue(connection.sendDatagram(bytes("wait"), 0, 4));
		network.settle();
		assertTrue(empty[0] > 0, "not asked about a datagram alone");
		assertEquals(-1, arrivals.streamBytesBeforeDatagram);

		// So is one stream on its own, and all of them together.
		writeThreeStreams(connection, 50_000);
		network.settle();
		network.settle();
		assertEquals(0, arrivals.total);
		assertEquals(-1, arrivals.streamBytesBeforeDatagram);
		// Once for each time the engine was advanced, which with a clock that jumps ahead is not often.
		assertTrue(asks[0] >= 3, "asked only " + asks[0] + " times");
		// The connection is none the worse for having had nothing to say.
		assertNull(clientSide.closed);

		// Let go, it all arrives, without anything having to prompt the connection.
		paused[0] = false;
		assertTrue(network.runUntil( () -> arrivals.finished.size() == 3 && arrivals.streamBytesBeforeDatagram >= 0, 60));
		for (int tag = 0; tag < 3; tag++)
			assertEquals(50_000, arrivals.received[tag]);
		assertEquals(0, arrivals.streamBytesBeforeDatagram);

		// A stream on its own is asked about as well.
		alone[0] = 0;
		arrivals.finished.clear();
		EngineStream stream = connection.openStream(false, null);
		stream.write(new byte[20_000], 0, 20_000);
		stream.finish();
		assertTrue(network.runUntil( () -> arrivals.finished.size() == 1, 60));
		assertTrue(alone[0] > 5, "asked about a lone stream only " + alone[0] + " times");
	}

	@Test
	void aSchedulerCanSendOneStreamAndKeepTheRestBack () {
		Arrivals arrivals = new Arrivals();
		EngineConnection connection = startConnected(arrivals);
		boolean[] paused = {true};
		connection.setSendScheduler( (c, ready, datagramWaiting, remaining) -> {
			if (!paused[0]) return null;
			// Stream 1 and nothing else.
			for (EngineStream stream : ready)
				if ((Integer)stream.getUserObject() == 1) return EngineSendBudget.of(stream).thenHold();
			return EngineSendBudget.hold();
		});
		writeThreeStreams(connection, 50_000);
		assertTrue(network.runUntil( () -> arrivals.finished.size() == 1, 60));
		network.settle();
		assertEquals(java.util.Arrays.asList(1), arrivals.finished);
		assertEquals(50_000, arrivals.received[1]);
		assertEquals(0, arrivals.received[0]);
		assertEquals(0, arrivals.received[2]);
		paused[0] = false;
		assertTrue(network.runUntil( () -> arrivals.finished.size() == 3, 60));
	}

	@Test
	void aSchedulerThatMisbehavesIsIgnored () {
		Arrivals arrivals = new Arrivals();
		EngineConnection connection = startConnected(arrivals);
		// Naming a stream of another connection, or nothing sensible, leaves the usual order.
		EngineStream[] foreign = new EngineStream[1];
		connection.setSendScheduler( (c, ready, datagramWaiting, remaining) -> EngineSendBudget.of(foreign[0]));
		Recorder other = new Recorder();
		EngineConnection second = client.engine.connect(server.address, options, other, network.now);
		foreign[0] = second.openStream(false, null);
		writeThreeStreams(connection, 100_000);
		assertTrue(network.runUntil( () -> arrivals.finished.size() == 3, 60));

		// One that throws does not stop anything being sent, and the failure reaches whoever drives the engine.
		connection.setSendScheduler( (c, ready, datagramWaiting, remaining) -> {
			throw new IllegalStateException("scheduler");
		});
		arrivals.finished.clear();
		writeThreeStreams(connection, 100_000);
		int failures = 0;
		for (int i = 0; i < 100_000 && arrivals.finished.size() < 3; i++) {
			try {
				network.runUntil( () -> arrivals.finished.size() == 3, 60);
			} catch (IllegalStateException ex) {
				assertEquals("scheduler", ex.getMessage());
				failures++;
			}
		}
		assertEquals(3, arrivals.finished.size());
		assertTrue(failures > 0);
	}

	@Test
	void exchangesDatagrams () {
		EngineConnection connection = startConnected();
		assertTrue(connection.maxDatagramSize() >= 1000, "max datagram size " + connection.maxDatagramSize());

		assertTrue(connection.sendDatagram(bytes("xping"), 1, 4));
		assertTrue(serverSide.connection.sendDatagram(bytes("pong"), 0, 4));
		assertTrue(network.runUntil( () -> !serverSide.datagrams.isEmpty() && !clientSide.datagrams.isEmpty(), 5));
		assertArrayEquals(bytes("ping"), serverSide.datagrams.get(0));
		assertArrayEquals(bytes("pong"), clientSide.datagrams.get(0));
	}

	@Test
	void smallDatagramsAndStreamDataShareAPacket () {
		EngineConnection connection = startConnected();
		// Let what follows the handshake settle, so that the packets counted are these alone.
		network.settle();
		int before = client.sent.size();
		for (int i = 0; i < 20; i++)
			assertTrue(connection.sendDatagram(new byte[] {(byte)i, 1, 2, 3, 4, 5, 6, 7, 8, 9}, 0, 10));
		EngineStream stream = connection.openStream(false, null);
		stream.write(bytes("with them"), 0, 9);
		stream.finish();
		assertTrue(network.runUntil( () -> serverSide.datagrams.size() == 20 && !serverSide.streams.isEmpty()
			&& serverSide.streams.get(0).finished, 5));
		// In the order they were sent, and all of it in one packet where it used to take twenty-one.
		for (int i = 0; i < 20; i++)
			assertEquals(i, serverSide.datagrams.get(i)[0]);
		assertArrayEquals(bytes("with them"), serverSide.streams.get(0).data.toByteArray());
		int packets = 0;
		for (byte[] packet : client.sent.subList(before, client.sent.size()))
			if (packet.length > 200) packets++;
		assertEquals(1, packets, "packets carrying the data");

		// More than one packet's worth still all arrives.
		serverSide.datagrams.clear();
		for (int i = 0; i < 40; i++)
			assertTrue(connection.sendDatagram(new byte[100], 0, 100));
		assertTrue(network.runUntil( () -> serverSide.datagrams.size() == 40, 5));
	}

	@Test
	void dropsDatagramsThatCannotBeSent () {
		start();
		EngineConnection connection = connect();
		assertEquals(0, connection.maxDatagramSize());
		assertFalse(connection.sendDatagram(bytes("early"), 0, 5));

		assertTrue(network.runUntil( () -> clientSide.connected, 5));
		byte[] tooLong = new byte[connection.maxDatagramSize() + 1];
		assertFalse(connection.sendDatagram(tooLong, 0, tooLong.length));
		assertTrue(connection.sendDatagram(tooLong, 0, tooLong.length - 1));
		assertTrue(network.runUntil( () -> !serverSide.datagrams.isEmpty(), 5));
		assertEquals(tooLong.length - 1, serverSide.datagrams.get(0).length);
	}

	// --- Closing ---

	@Test
	void closingTellsBothSides () {
		EngineConnection connection = startConnected();
		EngineStream stream = connection.openStream(true, null);
		connection.close(42, "bye");
		assertFalse(connection.isConnected());

		assertTrue(network.runUntil( () -> clientSide.closed != null && serverSide.closed != null, 5));
		assertEquals(EngineCloseReason.Kind.APPLICATION, clientSide.closed.kind);
		assertFalse(clientSide.closed.byPeer);
		assertEquals(42, clientSide.closed.errorCode);

		assertEquals(EngineCloseReason.Kind.APPLICATION, serverSide.closed.kind);
		assertTrue(serverSide.closed.byPeer);
		assertEquals(42, serverSide.closed.errorCode);
		assertEquals("bye", serverSide.closed.message);
		assertFalse(serverSide.connection.isConnected());

		// Everything belonging to a closed connection is inert, not dangerous.
		stream.write(bytes("late"), 0, 4);
		stream.finish();
		assertEquals(0, stream.bufferedBytes());
		assertFalse(connection.sendDatagram(bytes("late"), 0, 4));
		connection.close(1, "again");
		assertThrows(IllegalStateException.class, () -> connection.openStream(true, null));
	}

	@Test
	void aListenerCanCloseTheConnectionItIsBeingToldAbout () {
		start();
		serverSide.echoStreams = true;
		EngineConnection connection = connect();
		Recorder.StreamRecord reply = new Recorder.StreamRecord() {
			@Override
			public void onFinished (EngineStream stream) {
				stream.connection().close(5, "done");
			}
		};
		EngineStream stream = connection.openStream(true, reply);
		stream.write(bytes("x"), 0, 1);
		stream.finish();

		assertTrue(network.runUntil( () -> serverSide.closed != null && clientSide.closed != null, 5));
		assertEquals(5, serverSide.closed.errorCode);
	}

	@Test
	void timesOutWhenThePeerGoesSilent () {
		clientConfig.idleTimeoutMillis = 5_000;
		startConnected();
		network.blackhole = true;

		long started = network.now;
		assertTrue(network.runUntil( () -> clientSide.closed != null, 60));
		assertEquals(EngineCloseReason.Kind.TIMEOUT, clientSide.closed.kind);
		assertFalse(clientSide.closed.byPeer);
		assertEquals(5.0, (network.now - started) / 1e9, 1.0);
	}

	// --- The engine itself ---

	@Test
	void servesSeveralClientsAtOnce () {
		start();
		List<Recorder> clients = new ArrayList<>();
		List<Recorder.StreamRecord> replies = new ArrayList<>();
		List<Recorder> serverSides = new ArrayList<>();
		((NativeQuicEngine)server.engine).setAcceptor(connection -> {
			Recorder recorder = new Recorder();
			recorder.echoStreams = true;
			serverSides.add(recorder);
			return recorder;
		});
		for (int i = 0; i < 5; i++) {
			TestNetwork.Endpoint endpoint = network.attach("client" + i, engine(new QuicEngineConfig()));
			Recorder recorder = new Recorder();
			clients.add(recorder);
			EngineConnection connection = endpoint.engine.connect(server.address, options, recorder, network.now);
			Recorder.StreamRecord reply = new Recorder.StreamRecord();
			replies.add(reply);
			EngineStream stream = connection.openStream(true, reply);
			stream.write(new byte[] {(byte)i}, 0, 1);
			stream.finish();
		}

		assertTrue(network.runUntil( () -> replies.stream().allMatch(reply -> reply.finished), 10));
		for (int i = 0; i < 5; i++)
			assertArrayEquals(new byte[] {(byte)i}, replies.get(i).data.toByteArray());
		assertEquals(5, serverSides.size());
	}

	@Test
	void opensAndClosesManyConnectionsInSuccession () {
		start();
		for (int i = 0; i < 100; i++) {
			Recorder recorder = new Recorder();
			EngineConnection connection = client.engine.connect(server.address, options, recorder, network.now);
			assertTrue(network.runUntil( () -> recorder.connected, 5));
			connection.close(i, "next");
			int expected = i;
			assertTrue(network.runUntil( () -> serverSide.closed != null && serverSide.closed.errorCode == expected, 5));
		}
		assertEquals(100, accepted);
	}

	@Test
	void offersItsVersionToAClientSpeakingAnUnknownOne () {
		start();
		byte[] packet = new byte[1200];
		packet[0] = (byte)0xC0;
		packet[1] = packet[2] = packet[3] = packet[4] = 0x0A;
		packet[5] = 8;
		packet[14] = 4;
		server.engine.receive(client.address, ByteBuffer.wrap(packet), network.now);
		server.engine.advance(network.now, server);

		assertEquals(1, server.sent.size());
		byte[] reply = server.sent.get(0);
		VersionCid header = new VersionCid();
		assertEquals(0, Ngtcp2.decodeVersionCid(header, reply, reply.length, 0));
		assertEquals(0, header.version());
		// The reply carries the client's own connection IDs back, swapped.
		assertEquals(4, header.dcidLength());
		assertEquals(8, header.scidLength());
		assertEquals(Ngtcp2.PROTO_VER_V1, ByteBuffer.wrap(reply, reply.length - 4, 4).getInt());
	}

	@Test
	void ignoresPacketsThatBelongToNothing () {
		start();
		byte[] garbage = randomBytes(300);
		garbage[0] &= 0x7F;
		server.engine.receive(client.address, ByteBuffer.wrap(garbage), network.now);
		server.engine.receive(client.address, ByteBuffer.allocate(0), network.now);
		assertEquals(Long.MAX_VALUE, server.engine.advance(network.now, server));
		assertTrue(server.sent.isEmpty());
	}

	@Test
	void anExceptionFromAListenerReachesWhoeverIsDrivingTheEngine () {
		start();
		client.engine.connect(server.address, options, new Recorder() {
			@Override
			public void onConnected (EngineConnection connection) {
				throw new IllegalStateException("listener bug");
			}
		}, network.now);

		IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> network.runUntil( () -> false, 5));
		assertEquals("listener bug", thrown.getMessage());
	}

	@Test
	void cannotBeDrivenFromInsideAListener () {
		start();
		List<Throwable> caught = new ArrayList<>();
		client.engine.connect(server.address, options, new Recorder() {
			@Override
			public void onConnected (EngineConnection connection) {
				try {
					client.engine.advance(network.now, client);
				} catch (IllegalStateException ex) {
					caught.add(ex);
				}
				super.onConnected(connection);
			}
		}, network.now);

		assertTrue(network.runUntil( () -> !caught.isEmpty(), 5));
	}

	@Test
	void rejectsUseAfterDispose () {
		EngineConnection connection = startConnected();
		EngineStream stream = connection.openStream(true, null);
		NativeQuicEngine engine = (NativeQuicEngine)client.engine;
		engine.dispose();
		engine.dispose();

		assertThrows(IllegalStateException.class, () -> engine.advance(network.now, client));
		assertThrows(IllegalStateException.class, () -> engine.receive(server.address, ByteBuffer.allocate(10), network.now));
		assertThrows(IllegalStateException.class, () -> engine.connect(server.address, options, null, network.now));
		// Its connections are gone, and safe to touch.
		assertFalse(connection.isConnected());
		stream.write(bytes("late"), 0, 4);
		assertEquals(0, connection.maxDatagramSize());
	}

	@Test
	void rejectsBadConfiguration () {
		QuicEngineConfig keyless = new QuicEngineConfig();
		keyless.certificateChainPem = certificate.certificatePem;
		assertThrows(IllegalArgumentException.class, () -> new NativeQuicEngine(keyless));

		QuicEngineConfig mismatched = new QuicEngineConfig();
		mismatched.certificateChainPem = certificate.certificatePem;
		mismatched.privateKeyPem = SelfSignedCertificate.generate("other", 1).privateKeyPem;
		assertThrows(IllegalArgumentException.class, () -> new NativeQuicEngine(mismatched));

		start();
		EngineConnectOptions badHash = new EngineConnectOptions("localhost");
		badHash.serverCertificateHashes = new byte[][] {new byte[31]};
		assertThrows(IllegalArgumentException.class, () -> client.engine.connect(server.address, badHash, null, network.now));
	}
}

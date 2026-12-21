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

package com.hirshi001.quicgdx.webtransport;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.hirshi001.quicgdx.engine.EngineCloseReason;
import com.hirshi001.quicgdx.engine.EngineConnectOptions;
import com.hirshi001.quicgdx.engine.EngineConnection;
import com.hirshi001.quicgdx.engine.EngineConnectionListener;
import com.hirshi001.quicgdx.engine.EngineStream;
import com.hirshi001.quicgdx.engine.EngineStreamListener;
import com.hirshi001.quicgdx.engine.NativeQuicEngine;
import com.hirshi001.quicgdx.engine.QuicEngineConfig;
import com.hirshi001.quicgdx.engine.SelfSignedCertificate;

/**
 * Runs a WebTransport server against this module's own client end, and against hand-made HTTP/3, over a network that exists
 * only in memory. What this cannot show is that a browser agrees with either of them.
 */
@Timeout(60)
class WebTransportTest {
	private static SelfSignedCertificate certificate;

	private final TestNetwork network = new TestNetwork();
	private final List<NativeQuicEngine> engines = new ArrayList<>();
	private final QuicEngineConfig serverConfig = new QuicEngineConfig();
	private final QuicEngineConfig clientConfig = new QuicEngineConfig();

	private TestNetwork.Endpoint server;
	private TestNetwork.Endpoint client;
	private final SessionRecorder serverSide = new SessionRecorder();
	private final SessionRecorder clientSide = new SessionRecorder();
	private WebTransportAcceptor acceptor = session -> {
		serverSide.session = session;
		return serverSide;
	};
	private Http3Connection http3;

	@BeforeAll
	static void generateCertificate () {
		certificate = SelfSignedCertificate.generate("localhost", 7);
	}

	@AfterEach
	void disposeEngines () {
		for (NativeQuicEngine engine : engines)
			engine.dispose();
	}

	private void start () {
		serverConfig.certificateChainPem = certificate.certificatePem;
		serverConfig.privateKeyPem = certificate.privateKeyPem;
		serverConfig.applicationProtocols = new String[] {"h3", "quicgdx"};
		NativeQuicEngine serverEngine = new NativeQuicEngine(serverConfig);
		engines.add(serverEngine);
		serverEngine.setAcceptor(new WebTransportHandler(session -> acceptor.accept(session)));
		server = network.attach("server", serverEngine);
		NativeQuicEngine clientEngine = new NativeQuicEngine(clientConfig);
		engines.add(clientEngine);
		client = network.attach("client", clientEngine);
	}

	private EngineConnectOptions options (String protocol) {
		EngineConnectOptions options = new EngineConnectOptions("localhost");
		options.applicationProtocol = protocol;
		options.serverCertificateHashes = new byte[][] {certificate.sha256()};
		return options;
	}

	/** Connects this module's own client end and asks for a session. */
	private WtSession request (String path) {
		http3 = new Http3Connection(true, null);
		client.engine.connect(server.address, options("h3"), http3, network.now);
		WtSession session = http3.openSession("localhost:7777", path, "https://game.example", clientSide);
		clientSide.session = session;
		return session;
	}

	private WtSession startSession () {
		start();
		WtSession session = request("/play");
		assertTrue(network.runUntil( () -> session.isOpen() && serverSide.session != null, 5));
		return session;
	}

	/** Connects a client that speaks QUIC but leaves the HTTP/3 to the test. */
	private EngineConnection connectRaw (EngineConnectionListener listener) {
		EngineConnection connection = client.engine.connect(server.address, options("h3"), listener, network.now);
		assertTrue(network.runUntil(connection::isConnected, 5));
		return connection;
	}

	private static byte[] bytes (String text) {
		return text.getBytes(StandardCharsets.UTF_8);
	}

	private static String text (ByteArrayOutputStream data) {
		return new String(data.toByteArray(), StandardCharsets.UTF_8);
	}

	private static byte[] requestFrame (String... headers) {
		byte[] block = Qpack.encode(headers);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ByteQueue.putVarint(out, Http3Connection.FRAME_HEADERS);
		ByteQueue.putVarint(out, block.length);
		out.write(block, 0, block.length);
		return out.toByteArray();
	}

	private static final String[] SESSION_REQUEST = {":method", "CONNECT", ":protocol", "webtransport", ":scheme", "https",
		":authority", "localhost", ":path", "/"};

	/** Remembers what arrives on one stream. */
	private static class RawStream implements EngineStreamListener {
		final ByteArrayOutputStream data = new ByteArrayOutputStream();
		boolean finished;
		Long resetCode;

		@Override
		public void onData (EngineStream stream, byte[] bytes, int offset, int length) {
			data.write(bytes, offset, length);
		}

		@Override
		public void onFinished (EngineStream stream) {
			finished = true;
		}

		@Override
		public void onReset (EngineStream stream, long errorCode) {
			resetCode = errorCode;
		}
	}

	/** Accepts every stream, as an HTTP/3 peer must, and remembers how the connection ended. */
	private static class RawConnection implements EngineConnectionListener {
		EngineCloseReason closed;

		@Override
		public EngineStreamListener onStreamOpened (EngineConnection connection, EngineStream stream) {
			return new RawStream();
		}

		@Override
		public void onClosed (EngineConnection connection, EngineCloseReason reason) {
			closed = reason;
		}
	}

	// --- Sessions ---

	@Test
	void opensASession () {
		WtSession session = startSession();

		assertEquals("/play", serverSide.session.path());
		assertEquals("localhost:7777", serverSide.session.authority());
		assertEquals("https://game.example", serverSide.session.origin());
		assertTrue(serverSide.session.isOpen());
		assertEquals("h3", serverSide.session.connection().applicationProtocol());
		assertNull(serverSide.closed);
		assertNull(clientSide.closed);
		assertSame(http3.connection, session.connection());
	}

	@Test
	void acceptsTheNameTheProtocolWentByInEarlierDrafts () {
		start();
		http3 = new Http3Connection(true, null);
		http3.requestProtocol = "webtransport";
		client.engine.connect(server.address, options("h3"), http3, network.now);
		WtSession session = http3.openSession("localhost", "/", null, clientSide);

		assertTrue(network.runUntil(session::isOpen, 5));
		assertNull(serverSide.session.origin());
	}

	@Test
	void theAcceptorCanRefuseASession () {
		acceptor = session -> null;
		start();
		WtSession session = request("/nothing-here");

		assertTrue(network.runUntil( () -> clientSide.closed != null, 5));
		assertEquals(EngineCloseReason.Kind.CONNECT_FAILED, clientSide.closed.kind);
		assertEquals(404, clientSide.closed.errorCode);
		assertFalse(session.isOpen());
		assertThrows(IllegalStateException.class, () -> session.openStream(true, null));
	}

	@Test
	void theAcceptorCanUseTheSessionStraightAway () {
		acceptor = session -> {
			serverSide.session = session;
			WebTransportStream greeting = session.openStream(false, null);
			greeting.write(bytes("welcome"), 0, 7);
			greeting.finish();
			return serverSide;
		};
		start();
		request("/");

		assertTrue(network.runUntil( () -> !clientSide.streams.isEmpty() && clientSide.streams.get(0).finished, 5));
		assertEquals("welcome", text(clientSide.streams.get(0).data));
		assertFalse(clientSide.streams.get(0).stream.isBidirectional());
		assertFalse(clientSide.streams.get(0).stream.isLocal());
	}

	// --- Streams ---

	@Test
	void echoesOverAStreamTheClientOpens () {
		WtSession session = startSession();
		serverSide.echoStreams = true;
		SessionRecorder.StreamRecord reply = new SessionRecorder.StreamRecord();
		WebTransportStream stream = session.openStream(true, reply);
		stream.write(bytes("hello"), 0, 5);
		stream.finish();

		assertTrue(network.runUntil( () -> reply.finished, 5));
		assertEquals("hello", text(reply.data));
		assertEquals("hello", text(serverSide.streams.get(0).data));
		assertSame(serverSide.session, serverSide.streams.get(0).stream.session());
		assertTrue(stream.isLocal());
		assertThrows(IllegalStateException.class, () -> stream.write(bytes("x"), 0, 1));
	}

	@Test
	void theServerCanOpenStreamsOfBothKinds () {
		WtSession session = startSession();
		clientSide.echoStreams = true;
		SessionRecorder.StreamRecord reply = new SessionRecorder.StreamRecord();
		WebTransportStream both = serverSide.session.openStream(true, reply);
		both.write(bytes("ping"), 0, 4);
		both.finish();
		WebTransportStream oneWay = serverSide.session.openStream(false, null);
		oneWay.write(bytes("news"), 0, 4);
		oneWay.finish();

		assertTrue(network.runUntil( () -> reply.finished && clientSide.streams.size() == 2
			&& clientSide.streams.stream().allMatch(record -> record.finished), 5));
		assertEquals("ping", text(reply.data));
		List<String> received = Arrays.asList(text(clientSide.streams.get(0).data), text(clientSide.streams.get(1).data));
		assertTrue(received.contains("ping") && received.contains("news"), received.toString());
		assertTrue(session.isOpen());
	}

	@Test
	void transfersALotInBothDirections () {
		WtSession session = startSession();
		serverSide.echoStreams = true;
		byte[] payload = new byte[1024 * 1024];
		new Random(5).nextBytes(payload);
		SessionRecorder.StreamRecord reply = new SessionRecorder.StreamRecord();
		WebTransportStream stream = session.openStream(true, reply);
		stream.write(payload, 0, payload.length);
		stream.finish();

		assertTrue(network.runUntil( () -> reply.finished, 60));
		assertArrayEquals(payload, reply.data.toByteArray());
	}

	@Test
	void resetAndStopCodesArriveAsSent () {
		WtSession session = startSession();
		SessionRecorder.StreamRecord mine = new SessionRecorder.StreamRecord();
		WebTransportStream stream = session.openStream(true, mine);
		stream.write(bytes("x"), 0, 1);
		assertTrue(network.runUntil( () -> !serverSide.streams.isEmpty(), 5));

		stream.reset(0xFFFFFFFFL);
		assertTrue(network.runUntil( () -> serverSide.streams.get(0).resetCode != null, 5));
		assertEquals(0xFFFFFFFFL, serverSide.streams.get(0).resetCode.longValue());

		// The other direction, on a second stream.
		SessionRecorder.StreamRecord other = new SessionRecorder.StreamRecord();
		session.openStream(true, other).write(bytes("y"), 0, 1);
		assertTrue(network.runUntil( () -> serverSide.streams.size() == 2, 5));
		serverSide.streams.get(1).stream.stopReading(30);
		assertTrue(network.runUntil( () -> other.stoppedCode != null, 5));
		assertEquals(30L, other.stoppedCode.longValue());
		assertThrows(IllegalArgumentException.class, () -> stream.reset(0x100000000L));
		assertThrows(IllegalArgumentException.class, () -> stream.stopReading(-1));
	}

	@Test
	void oneSideCanAbandonBothDirectionsOfAStream () {
		WtSession session = startSession();
		SessionRecorder.StreamRecord mine = new SessionRecorder.StreamRecord();
		session.openStream(true, mine).write(bytes("x"), 0, 1);
		assertTrue(network.runUntil( () -> !serverSide.streams.isEmpty(), 5));

		serverSide.streams.get(0).stream.reset(77);
		serverSide.streams.get(0).stream.stopReading(78);
		assertTrue(network.runUntil( () -> mine.resetCode != null && mine.stoppedCode != null, 5));
		assertEquals(77L, mine.resetCode.longValue());
		assertEquals(78L, mine.stoppedCode.longValue());
	}

	@Test
	void aRefusedStreamIsStoppedAndReset () {
		WtSession session = startSession();
		serverSide.refuseStreams = true;
		SessionRecorder.StreamRecord mine = new SessionRecorder.StreamRecord();
		session.openStream(true, mine).write(bytes("anyone?"), 0, 7);

		assertTrue(network.runUntil( () -> mine.stoppedCode != null && mine.resetCode != null, 5));
		assertEquals(0L, mine.stoppedCode.longValue());
		assertTrue(serverSide.streams.isEmpty());
		assertTrue(session.isOpen());
	}

	// --- Datagrams ---

	@Test
	void exchangesDatagrams () {
		WtSession session = startSession();
		assertEquals(session.connection().maxDatagramSize() - 1, session.maxDatagramSize());

		assertTrue(session.sendDatagram(bytes("xping"), 1, 4));
		assertTrue(serverSide.session.sendDatagram(bytes("pong"), 0, 4));
		byte[] largest = new byte[session.maxDatagramSize()];
		assertTrue(session.sendDatagram(largest, 0, largest.length));
		assertFalse(session.sendDatagram(new byte[largest.length + 1], 0, largest.length + 1));

		assertTrue(network.runUntil( () -> serverSide.datagrams.size() == 2 && !clientSide.datagrams.isEmpty(), 5));
		assertArrayEquals(bytes("ping"), serverSide.datagrams.get(0));
		assertEquals(largest.length, serverSide.datagrams.get(1).length);
		assertArrayEquals(bytes("pong"), clientSide.datagrams.get(0));
	}

	// --- Closing ---

	@Test
	void theClientClosingTellsTheServer () {
		WtSession session = startSession();
		WebTransportStream stream = serverSide.session.openStream(true, null);
		session.close(4000000000L, "gone fishing");
		assertNotNull(clientSide.closed);
		assertFalse(clientSide.closed.byPeer);
		assertFalse(session.isOpen());

		assertTrue(network.runUntil( () -> serverSide.closed != null, 5));
		assertEquals(EngineCloseReason.Kind.APPLICATION, serverSide.closed.kind);
		assertTrue(serverSide.closed.byPeer);
		assertEquals(4000000000L, serverSide.closed.errorCode);
		assertEquals("gone fishing", serverSide.closed.message);
		assertFalse(serverSide.session.isOpen());

		// What belonged to the session is inert, not dangerous.
		stream.write(bytes("late"), 0, 4);
		stream.finish();
		assertFalse(serverSide.session.sendDatagram(bytes("late"), 0, 4));
		assertEquals(0, serverSide.session.maxDatagramSize());
		serverSide.session.close(1, "again");
		assertThrows(IllegalStateException.class, () -> serverSide.session.openStream(true, null));
		// The connection is the client's to close.
		assertTrue(serverSide.session.connection().isConnected());
	}

	@Test
	void theServerClosingTellsTheClientAndEndsItsStreams () {
		WtSession session = startSession();
		SessionRecorder.StreamRecord mine = new SessionRecorder.StreamRecord();
		WebTransportStream stream = session.openStream(true, mine);
		stream.write(bytes("x"), 0, 1);
		assertTrue(network.runUntil( () -> !serverSide.streams.isEmpty(), 5));

		serverSide.session.close(7, "server shutting down");
		assertTrue(network.runUntil( () -> clientSide.closed != null, 5));
		assertTrue(clientSide.closed.byPeer);
		assertEquals(7, clientSide.closed.errorCode);
		assertEquals("server shutting down", clientSide.closed.message);
		assertThrows(IllegalArgumentException.class, () -> session.close(-1, ""));
		assertThrows(IllegalArgumentException.class, () -> session.close(0, new String(new char[1025]).replace('\0', 'a')));
	}

	@Test
	void aSessionEndsWhenItsConnectionIsLost () {
		clientConfig.idleTimeoutMillis = 5_000;
		serverConfig.idleTimeoutMillis = 5_000;
		startSession();
		network.blackhole = true;

		assertTrue(network.runUntil( () -> clientSide.closed != null && serverSide.closed != null, 60));
		assertEquals(EngineCloseReason.Kind.TIMEOUT, clientSide.closed.kind);
		assertEquals(EngineCloseReason.Kind.TIMEOUT, serverSide.closed.kind);
		assertFalse(serverSide.session.isOpen());
	}

	@Test
	void aConnectionCanHoldOneSessionAfterAnother () {
		WtSession first = startSession();
		first.close(1, "first");
		assertTrue(network.runUntil( () -> serverSide.closed != null, 5));

		// The same connection, and a second request on it, made by hand.
		serverSide.closed = null;
		RawStream response = new RawStream();
		EngineStream request = http3.connection.openStream(true, response);
		byte[] frame = requestFrame(SESSION_REQUEST);
		request.write(frame, 0, frame.length);
		assertTrue(network.runUntil( () -> response.data.size() > 0, 5));
		assertEquals(request.id(), ((WtSession)serverSide.session).id());
		assertTrue(serverSide.session.isOpen());
	}

	// --- Hand-made HTTP/3 ---

	@Test
	void aSecondSessionAtTheSameTimeIsTurnedAway () {
		startSession();
		RawStream response = new RawStream();
		EngineStream request = http3.connection.openStream(true, response);
		byte[] frame = requestFrame(SESSION_REQUEST);
		request.write(frame, 0, frame.length);

		assertTrue(network.runUntil( () -> response.resetCode != null, 5));
		assertEquals(Http3Error.REQUEST_REJECTED, response.resetCode.longValue());
		assertTrue(serverSide.session.isOpen());
	}

	@Test
	void aStreamThatArrivesBeforeItsSessionWaitsForIt () {
		start();
		RawConnection rawListener = new RawConnection();
		EngineConnection connection = connectRaw(rawListener);
		// The request stream is opened first, so that it has the lower ID, but nothing is sent on it yet.
		RawStream response = new RawStream();
		EngineStream request = connection.openStream(true, response);
		EngineStream early = connection.openStream(true, new RawStream());
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ByteQueue.putVarint(out, Http3Connection.FRAME_WEBTRANSPORT_STREAM);
		ByteQueue.putVarint(out, request.id());
		out.write(bytes("early bird"), 0, 10);
		early.write(out.toByteArray(), 0, out.size());
		early.finish();
		network.settle();
		assertNull(serverSide.session);

		byte[] frame = requestFrame(SESSION_REQUEST);
		request.write(frame, 0, frame.length);
		assertTrue(network.runUntil( () -> !serverSide.streams.isEmpty() && serverSide.streams.get(0).finished, 5),
			"session " + serverSide.session + ", streams " + serverSide.streams.size() + ", response " + response.data.size()
				+ ", reset " + response.resetCode + ", ids " + request.id() + " " + early.id() + ", closed " + rawListener.closed);
		assertEquals("early bird", text(serverSide.streams.get(0).data));
		// The response is a HEADERS frame holding ":status: 200".
		assertArrayEquals(requestFrame(":status", "200"), response.data.toByteArray());
	}

	@Test
	void aStreamForASessionThatNeverWasIsTurnedAway () {
		WtSession session = startSession();
		session.close(0, "");
		assertTrue(network.runUntil( () -> serverSide.closed != null, 5));

		RawStream late = new RawStream();
		EngineStream stream = http3.connection.openStream(true, late);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ByteQueue.putVarint(out, Http3Connection.FRAME_WEBTRANSPORT_STREAM);
		ByteQueue.putVarint(out, session.id());
		stream.write(out.toByteArray(), 0, out.size());
		assertTrue(network.runUntil( () -> late.resetCode != null, 5));
		assertEquals(WebTransportErrors.SESSION_GONE, late.resetCode.longValue());
	}

	@Test
	void anOrdinaryWebRequestIsToldThereIsNothingHere () {
		start();
		EngineConnection connection = connectRaw(new RawConnection());
		RawStream response = new RawStream();
		EngineStream request = connection.openStream(true, response);
		byte[] frame = requestFrame(":method", "GET", ":scheme", "https", ":authority", "localhost", ":path", "/index.html");
		request.write(frame, 0, frame.length);
		request.finish();

		assertTrue(network.runUntil( () -> response.finished, 5));
		assertArrayEquals(requestFrame(":status", "404"), response.data.toByteArray());
		assertNull(serverSide.session);
		assertTrue(connection.isConnected());
	}

	@Test
	void aPeerThatBreaksHttp3LosesTheConnection () {
		start();
		RawConnection listener = new RawConnection();
		EngineConnection connection = connectRaw(listener);
		// A control stream must start with settings; this one starts with an empty DATA frame.
		EngineStream control = connection.openStream(false, null);
		control.write(new byte[] {0x00, 0x00, 0x00}, 0, 3);

		assertTrue(network.runUntil( () -> listener.closed != null, 5));
		assertTrue(listener.closed.byPeer);
		assertEquals(Http3Error.MISSING_SETTINGS, listener.closed.errorCode);
	}

	@Test
	void headersThatCannotBeReadLoseTheConnection () {
		start();
		RawConnection listener = new RawConnection();
		EngineConnection connection = connectRaw(listener);
		EngineStream request = connection.openStream(true, new RawStream());
		// A HEADERS frame whose block refers to a header table that was never agreed.
		request.write(new byte[] {0x01, 0x03, 0x05, 0x00, (byte)0x80}, 0, 5);

		assertTrue(network.runUntil( () -> listener.closed != null, 5));
		assertEquals(Http3Error.QPACK_DECOMPRESSION_FAILED, listener.closed.errorCode);
	}

	// --- Alongside raw QUIC ---

	@Test
	void oneEngineServesWebTransportAndRawQuic () {
		start();
		WebTransportHandler handler = new WebTransportHandler(acceptor);
		List<EngineConnection> raw = new ArrayList<>();
		((NativeQuicEngine)server.engine).setAcceptor(connection -> {
			if (WebTransportHandler.PROTOCOL.equals(connection.applicationProtocol())) return handler.accept(connection);
			raw.add(connection);
			return new RawConnection();
		});

		WtSession session = request("/");
		EngineConnection plain = client.engine.connect(server.address, options("quicgdx"), new RawConnection(), network.now);
		assertTrue(network.runUntil( () -> session.isOpen() && plain.isConnected(), 5));
		assertEquals(1, raw.size());
		assertEquals("quicgdx", raw.get(0).applicationProtocol());
		assertNotNull(serverSide.session);
	}

	@Test
	void theHandlerAloneRefusesOtherProtocols () {
		start();
		RawConnection listener = new RawConnection();
		client.engine.connect(server.address, options("quicgdx"), listener, network.now);

		assertTrue(network.runUntil( () -> listener.closed != null, 5));
		assertTrue(listener.closed.byPeer);
		assertNull(serverSide.session);
	}
}

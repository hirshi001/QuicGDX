package com.hirshi001.quicgdx.server;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.hirshi001.quicgdx.SendBudget;
import com.hirshi001.quicgdx.CloseReason;
import com.hirshi001.quicgdx.ConnectOptions;
import com.hirshi001.quicgdx.ConnectionListener;
import com.hirshi001.quicgdx.Protocol;
import com.hirshi001.quicgdx.QuicConnection;
import com.hirshi001.quicgdx.QuicStream;
import com.hirshi001.quicgdx.StreamListener;
import com.hirshi001.quicgdx.client.NativeQuicClient;
import com.hirshi001.quicgdx.engine.EngineCloseReason;
import com.hirshi001.quicgdx.engine.NativeQuicEngine;
import com.hirshi001.quicgdx.engine.QuicEngineConfig;
import com.hirshi001.quicgdx.engine.SelfSignedCertificate;
import com.hirshi001.quicgdx.transport.ReceiveMode;
import com.hirshi001.quicgdx.transport.UdpTransport;
import com.hirshi001.quicgdx.webtransport.WebTransportSession;
import com.hirshi001.quicgdx.webtransport.WebTransportSessionListener;
import com.hirshi001.quicgdx.webtransport.WebTransportStream;
import com.hirshi001.quicgdx.webtransport.WebTransportStreamListener;
import com.hirshi001.quicgdx.webtransport.WebTransportTestClient;

/**
 * The library as a game sees it: a {@link NativeQuicServer} and a {@link NativeQuicClient}, each given nothing but calls to
 * {@code update()}, talking over real UDP sockets on this machine. A second kind of client stands in for a browser.
 */
@Timeout(30)
class NativeQuicServerTest {
	private static SelfSignedCertificate certificate;

	/** Everything one side of a connection was told. Streams that arrive are echoed if asked. */
	private static class Recorder implements ConnectionListener {
		QuicConnection connection;
		boolean connected;
		CloseReason closed;
		boolean echo;
		final List<ByteArrayOutputStream> streams = new ArrayList<>();
		final List<QuicStream> streamHandles = new ArrayList<>();
		final List<Boolean> finished = new ArrayList<>();
		final List<byte[]> datagrams = new ArrayList<>();

		@Override
		public void onConnected (QuicConnection connection) {
			connected = true;
		}

		@Override
		public StreamListener onStreamOpened (QuicConnection connection, QuicStream stream) {
			streamHandles.add(stream);
			return collect();
		}

		/** A stream listener that gathers what arrives as the next entry of {@link #streams}. */
		StreamListener collect () {
			ByteArrayOutputStream data = new ByteArrayOutputStream();
			int index = streams.size();
			streams.add(data);
			finished.add(false);
			return new StreamListener() {
				@Override
				public void onData (QuicStream stream, byte[] bytes, int offset, int length) {
					data.write(bytes, offset, length);
					if (echo) stream.write(bytes, offset, length);
				}

				@Override
				public void onFinished (QuicStream stream) {
					finished.set(index, true);
					if (echo) stream.finish();
				}
			};
		}

		@Override
		public void onDatagram (QuicConnection connection, byte[] data, int offset, int length) {
			byte[] copy = new byte[length];
			System.arraycopy(data, offset, copy, 0, length);
			datagrams.add(copy);
		}

		@Override
		public void onClosed (QuicConnection connection, CloseReason reason) {
			closed = reason;
		}
	}

	private NativeQuicServer server;
	private NativeQuicClient client;
	private LoopbackClient clientParts;
	private final Recorder serverSide = new Recorder();
	private final Recorder clientSide = new Recorder();
	private final QuicServerConfig config = new QuicServerConfig();

	// The stand-in for a browser.
	private NativeQuicEngine browserEngine;
	private UdpTransport browserTransport;
	private final ByteBuffer buffer = ByteBuffer.allocateDirect(65536);

	@BeforeAll
	static void generateCertificate () {
		certificate = SelfSignedCertificate.generate("localhost", 7);
	}

	@AfterEach
	void dispose () {
		if (clientParts != null) clientParts.dispose();
		if (server != null) server.dispose();
		if (browserEngine != null) browserEngine.dispose();
		if (browserTransport != null) browserTransport.dispose();
	}

	private void start () {
		config.bindAddress = "127.0.0.1";
		config.certificateChainPem = certificate.certificatePem;
		config.privateKeyPem = certificate.privateKeyPem;
		server = NativeQuicServer.create(config);
		server.setAcceptor(connection -> {
			serverSide.connection = connection;
			return serverSide;
		});
		server.start();
		clientParts = new LoopbackClient();
		client = clientParts.client;
	}

	private ConnectOptions options () {
		ConnectOptions options = new ConnectOptions("127.0.0.1", server.port());
		options.serverCertificateHashes = new byte[][] {certificate.sha256()};
		return options;
	}

	/** Does what a game loop would, until the condition holds. */
	private void await (BooleanSupplier condition) {
		long deadline = System.nanoTime() + 15_000_000_000L;
		while (true) {
			server.update();
			if (client != null) client.update();
			if (browserEngine != null) {
				SocketAddress from;
				while ((from = browserTransport.receive(buffer.clear())) != null) {
					buffer.flip();
					browserEngine.receive(from, buffer, System.nanoTime());
				}
				browserEngine.advance(System.nanoTime(), browserTransport);
			}
			if (condition.getAsBoolean()) return;
			assertTrue(System.nanoTime() < deadline, "timed out");
			try {
				Thread.sleep(1);
			} catch (InterruptedException ex) {
				throw new AssertionError(ex);
			}
		}
	}

	private QuicConnection connect () {
		start();
		QuicConnection connection = client.connect(options(), clientSide);
		await( () -> clientSide.connected && serverSide.connection != null);
		return connection;
	}

	private WebTransportSession connectBrowser (WebTransportSessionListener listener) {
		browserEngine = new NativeQuicEngine(new QuicEngineConfig());
		browserTransport = new UdpTransport(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), ReceiveMode.SINGLE);
		return WebTransportTestClient.connect(browserEngine, new InetSocketAddress(InetAddress.getLoopbackAddress(), server.port()),
			certificate.sha256(), "/game", listener);
	}

	private static byte[] bytes (String text) {
		return text.getBytes(StandardCharsets.UTF_8);
	}

	private static String text (ByteArrayOutputStream data) {
		return new String(data.toByteArray(), StandardCharsets.UTF_8);
	}

	// --- Raw QUIC, client to server ---

	@Test
	void aClientConnectsAndTalksToTheServer () {
		QuicConnection connection = connect();
		assertTrue(connection.isConnected());
		assertEquals(Protocol.QUIC, connection.protocol());
		assertEquals(Protocol.QUIC, serverSide.connection.protocol());
		assertEquals(1, server.connectionCount());

		serverSide.echo = true;
		QuicStream stream = connection.openStream(true, clientSide.collect());
		stream.write(bytes("hello"), 0, 5);
		stream.finish();
		assertTrue(connection.sendDatagram(bytes("ping"), 0, 4));
		assertTrue(serverSide.connection.sendDatagram(bytes("pong"), 0, 4));

		await( () -> clientSide.finished.get(0) && !serverSide.datagrams.isEmpty() && !clientSide.datagrams.isEmpty());
		assertEquals("hello", text(clientSide.streams.get(0)));
		assertEquals("hello", text(serverSide.streams.get(0)));
		assertFalse(serverSide.streamHandles.get(0).isLocal());
		assertArrayEquals(bytes("ping"), serverSide.datagrams.get(0));
		assertArrayEquals(bytes("pong"), clientSide.datagrams.get(0));
	}

	@Test
	void theServerCanOpenStreamsToAClient () {
		connect();
		QuicStream stream = serverSide.connection.openStream(false, null);
		stream.write(bytes("news"), 0, 4);
		stream.finish();

		await( () -> !clientSide.finished.isEmpty() && clientSide.finished.get(0));
		assertEquals("news", text(clientSide.streams.get(0)));
	}

	@Test
	void closingReachesTheOtherSide () {
		QuicConnection connection = connect();
		connection.close(9, "done");
		assertNull(clientSide.closed);
		await( () -> clientSide.closed != null && serverSide.closed != null);
		assertEquals(CloseReason.Kind.APPLICATION, serverSide.closed.kind);
		assertTrue(serverSide.closed.byPeer);
		assertEquals(9, serverSide.closed.errorCode);
		assertEquals("done", serverSide.closed.message);
		assertFalse(clientSide.closed.byPeer);
		assertEquals(0, server.connectionCount());
		assertThrows(IllegalStateException.class, () -> connection.openStream(true, null));
	}

	@Test
	void anAcceptorCanRefuseAClient () {
		start();
		server.setAcceptor(connection -> null);
		client.connect(options(), clientSide);
		await( () -> clientSide.closed != null);
		assertTrue(clientSide.closed.byPeer, clientSide.closed.toString());
		assertEquals(0, server.connectionCount(), "accepted " + serverSide.connection);
	}

	@Test
	void aServerWithoutAnAcceptorRefusesEveryone () {
		start();
		server.setAcceptor(null);
		client.connect(options(), clientSide);
		await( () -> clientSide.closed != null);
		assertTrue(clientSide.closed.byPeer);
	}

	@Test
	void aHostThatCannotBeFoundFailsThroughTheListener () {
		start();
		QuicConnection connection = client.connect(new ConnectOptions("no-such-host.invalid", 1), clientSide);
		assertFalse(connection.isConnected());
		assertNull(clientSide.closed);
		await( () -> clientSide.closed != null);
		assertEquals(CloseReason.Kind.CONNECT_FAILED, clientSide.closed.kind);
		assertFalse(connection.sendDatagram(bytes("x"), 0, 1));
		connection.close(0, "");
		assertThrows(IllegalStateException.class, () -> connection.openStream(true, null));
	}

	@Test
	void disposingTheServerTellsItsClients () {
		connect();
		server.dispose();
		assertNotNull(serverSide.closed);
		assertFalse(serverSide.closed.byPeer);
		NativeQuicServer disposed = server;
		server = NativeQuicServer.create(config);
		server.start();
		await( () -> clientSide.closed != null);
		assertTrue(clientSide.closed.byPeer);
		assertEquals("server closed", clientSide.closed.message);
		disposed.update();
		disposed.dispose();
	}

	@Test
	void disposingTheClientTellsTheServer () {
		connect();
		client.dispose();
		client = null;
		assertNotNull(clientSide.closed);
		await( () -> serverSide.closed != null);
		assertTrue(serverSide.closed.byPeer);
	}

	@Test
	void aServerNeedsACertificate () {
		assertThrows(IllegalArgumentException.class, () -> NativeQuicServer.create(new QuicServerConfig()));
	}

	@Test
	void aServerMustBeStartedBeforeItIsUpdated () {
		QuicServerConfig config = new QuicServerConfig(0, certificate.certificatePem, certificate.privateKeyPem);
		NativeQuicServer unstarted = NativeQuicServer.create(config);
		// The socket is bound already, so the port is known.
		assertTrue(unstarted.port() > 0);
		assertThrows(IllegalStateException.class, unstarted::update);
		unstarted.start();

		// A port in use is found out on creating.
		QuicServerConfig taken = new QuicServerConfig(unstarted.port(), certificate.certificatePem, certificate.privateKeyPem);
		assertThrows(RuntimeException.class, () -> NativeQuicServer.create(taken));
		unstarted.update();
		assertThrows(IllegalStateException.class, unstarted::start);
		unstarted.dispose();
		assertThrows(IllegalStateException.class, unstarted::start);

		// One that is never started can still be disposed.
		NativeQuicServer.create(config).dispose();
	}

	// --- WebTransport, as a browser would ---

	/** What the stand-in browser was told. */
	private static class BrowserSide implements WebTransportSessionListener {
		EngineCloseReason closed;
		final List<byte[]> datagrams = new ArrayList<>();
		final ByteArrayOutputStream fromServer = new ByteArrayOutputStream();
		boolean serverStreamFinished;

		@Override
		public WebTransportStreamListener onStreamOpened (WebTransportSession session, WebTransportStream stream) {
			return new WebTransportStreamListener() {
				@Override
				public void onData (WebTransportStream s, byte[] data, int offset, int length) {
					fromServer.write(data, offset, length);
				}

				@Override
				public void onFinished (WebTransportStream s) {
					serverStreamFinished = true;
				}
			};
		}

		@Override
		public void onDatagram (WebTransportSession session, byte[] data, int offset, int length) {
			byte[] copy = new byte[length];
			System.arraycopy(data, offset, copy, 0, length);
			datagrams.add(copy);
		}

		@Override
		public void onClosed (WebTransportSession session, EngineCloseReason reason) {
			closed = reason;
		}
	}

	@Test
	void aBrowserIsServedThroughTheSameApi () {
		start();
		serverSide.echo = true;
		BrowserSide browser = new BrowserSide();
		WebTransportSession session = connectBrowser(browser);
		await( () -> session.isOpen() && serverSide.connection != null);
		assertEquals(Protocol.WEBTRANSPORT, serverSide.connection.protocol());
		assertTrue(serverSide.connection.isConnected());
		assertEquals(1, server.connectionCount());

		// A stream from the browser, echoed.
		ByteArrayOutputStream echoed = new ByteArrayOutputStream();
		boolean[] echoFinished = {false};
		WebTransportStream stream = session.openStream(true, new WebTransportStreamListener() {
			@Override
			public void onData (WebTransportStream s, byte[] data, int offset, int length) {
				echoed.write(data, offset, length);
			}

			@Override
			public void onFinished (WebTransportStream s) {
				echoFinished[0] = true;
			}
		});
		stream.write(bytes("from the browser"), 0, 16);
		stream.finish();
		// A stream and a datagram from the server, and a datagram to it.
		QuicStream toBrowser = serverSide.connection.openStream(false, null);
		toBrowser.write(bytes("to the browser"), 0, 14);
		toBrowser.finish();
		assertTrue(serverSide.connection.sendDatagram(bytes("pong"), 0, 4));
		assertTrue(session.sendDatagram(bytes("ping"), 0, 4));

		await( () -> echoFinished[0] && browser.serverStreamFinished && !browser.datagrams.isEmpty()
			&& !serverSide.datagrams.isEmpty());
		assertEquals("from the browser", text(echoed));
		assertEquals("from the browser", text(serverSide.streams.get(0)));
		assertTrue(serverSide.streamHandles.get(0).isBidirectional());
		assertEquals("to the browser", text(browser.fromServer));
		assertArrayEquals(bytes("pong"), browser.datagrams.get(0));
		assertArrayEquals(bytes("ping"), serverSide.datagrams.get(0));
	}

	@Test
	void closingABrowsersConnectionWaitsForTheNextUpdate () {
		start();
		BrowserSide browser = new BrowserSide();
		WebTransportSession session = connectBrowser(browser);
		await( () -> session.isOpen() && serverSide.connection != null);

		serverSide.connection.close(5, "kicked");
		// As with any connection: closed at once as far as the game can tell, but the listener hears of it from update().
		assertFalse(serverSide.connection.isConnected());
		assertNull(serverSide.closed);
		await( () -> serverSide.closed != null && browser.closed != null);
		assertFalse(serverSide.closed.byPeer);
		assertEquals(5, serverSide.closed.errorCode);
		assertTrue(browser.closed.byPeer);
		assertEquals(5, browser.closed.errorCode);
		assertEquals("kicked", browser.closed.message);
		assertEquals(0, server.connectionCount());
	}

	@Test
	void aBrowserClosingIsReported () {
		start();
		BrowserSide browser = new BrowserSide();
		WebTransportSession session = connectBrowser(browser);
		await( () -> session.isOpen() && serverSide.connection != null);

		session.close(3, "tab closed");
		await( () -> serverSide.closed != null);
		assertEquals(CloseReason.Kind.APPLICATION, serverSide.closed.kind);
		assertTrue(serverSide.closed.byPeer);
		assertEquals(3, serverSide.closed.errorCode);
		assertEquals("tab closed", serverSide.closed.message);
	}

	@Test
	void browsersCanBeTurnedAway () {
		config.webTransport = false;
		start();
		BrowserSide browser = new BrowserSide();
		connectBrowser(browser);
		await( () -> browser.closed != null);
		assertEquals(EngineCloseReason.Kind.CONNECT_FAILED, browser.closed.kind);
		assertNull(serverSide.connection);
	}

	// --- The order of sending ---

	/** Has the server open three streams, write as much to each, and send the highest-numbered first. */
	private void sendThreeStreamsHighestFirst (QuicConnection connection) {
		connection.setSendScheduler( (c, ready, datagramWaiting, remaining) -> {
			assertSame(connection, c);
			QuicStream best = ready.get(0);
			for (QuicStream stream : ready)
				if ((Integer)stream.getUserObject() > (Integer)best.getUserObject()) best = stream;
			return SendBudget.of(best);
		});
		for (int tag = 0; tag < 3; tag++) {
			byte[] payload = new byte[300_000];
			java.util.Arrays.fill(payload, (byte)tag);
			QuicStream stream = connection.openStream(false, null);
			assertNull(stream.getUserObject());
			stream.setUserObject(tag);
			stream.write(payload, 0, payload.length);
			stream.finish();
		}
	}

	@Test
	void aSchedulerOrdersWhatTheServerSendsAClient () {
		start();
		List<Integer> finished = new ArrayList<>();
		client.connect(options(), new ConnectionListener() {
			@Override
			public StreamListener onStreamOpened (QuicConnection connection, QuicStream stream) {
				return new StreamListener() {
					int tag;

					@Override
					public void onData (QuicStream s, byte[] data, int offset, int length) {
						tag = data[offset];
					}

					@Override
					public void onFinished (QuicStream s) {
						finished.add(tag);
					}
				};
			}
		});
		await( () -> serverSide.connection != null);
		sendThreeStreamsHighestFirst(serverSide.connection);
		await( () -> finished.size() == 3);
		assertEquals(java.util.Arrays.asList(2, 1, 0), finished);
	}

	@Test
	void aSchedulerOrdersWhatTheServerSendsABrowser () {
		start();
		List<Integer> finished = new ArrayList<>();
		WebTransportSession session = connectBrowser(new WebTransportSessionListener() {
			@Override
			public WebTransportStreamListener onStreamOpened (WebTransportSession s, WebTransportStream stream) {
				return new WebTransportStreamListener() {
					int tag;

					@Override
					public void onData (WebTransportStream st, byte[] data, int offset, int length) {
						tag = data[offset];
					}

					@Override
					public void onFinished (WebTransportStream st) {
						finished.add(tag);
					}
				};
			}
		});
		await( () -> session.isOpen() && serverSide.connection != null);
		sendThreeStreamsHighestFirst(serverSide.connection);
		await( () -> finished.size() == 3);
		assertEquals(java.util.Arrays.asList(2, 1, 0), finished);
		// The session is none the worse for it.
		serverSide.connection.setSendScheduler(null);
		assertTrue(serverSide.connection.sendDatagram(bytes("still here"), 0, 10));
		assertTrue(session.isOpen());
	}

	@Test
	void bothKindsOfClientAtOnce () {
		QuicConnection connection = connect();
		QuicConnection first = serverSide.connection;
		BrowserSide browser = new BrowserSide();
		WebTransportSession session = connectBrowser(browser);
		await( () -> session.isOpen() && serverSide.connection != first);

		assertEquals(Protocol.QUIC, first.protocol());
		assertEquals(Protocol.WEBTRANSPORT, serverSide.connection.protocol());
		assertEquals(2, server.connectionCount());
		assertTrue(connection.isConnected());
	}
}

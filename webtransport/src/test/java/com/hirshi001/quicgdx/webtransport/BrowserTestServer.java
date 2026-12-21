package com.hirshi001.quicgdx.webtransport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import com.hirshi001.quicgdx.engine.EngineCloseReason;
import com.hirshi001.quicgdx.engine.NativeQuicEngine;
import com.hirshi001.quicgdx.engine.QuicEngineConfig;
import com.hirshi001.quicgdx.engine.SelfSignedCertificate;
import com.hirshi001.quicgdx.transport.ReceiveMode;
import com.hirshi001.quicgdx.transport.UdpTransport;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * A WebTransport server for trying real browsers against, run with {@code ./gradlew :webtransport:browserTestServer}. It
 * also serves, over plain HTTP, a page that connects to it and puts it through its paces; open the address it prints. The
 * page's results appear on the page and in this program's output.
 * <p>
 * What the server does for the page: sends "welcome" on a one-way stream when a session opens; echoes two-way streams and
 * datagrams; answers a one-way stream with a datagram saying how many bytes it carried; and closes the session with code 42
 * when a two-way stream says "close me".
 */
public final class BrowserTestServer {
	private BrowserTestServer () {
	}

	public static void main (String[] args) throws Exception {
		int quicPort = args.length > 0 ? Integer.parseInt(args[0]) : 4433;
		int httpPort = args.length > 1 ? Integer.parseInt(args[1]) : 8080;
		InetAddress loopback = InetAddress.getLoopbackAddress();

		// Browsers accept a certificate by its hash only if it is valid for no more than two weeks.
		SelfSignedCertificate certificate = SelfSignedCertificate.generate("127.0.0.1", 10);
		QuicEngineConfig config = new QuicEngineConfig();
		config.certificateChainPem = certificate.certificatePem;
		config.privateKeyPem = certificate.privateKeyPem;
		config.applicationProtocols = new String[] {WebTransportHandler.PROTOCOL};
		NativeQuicEngine engine = new NativeQuicEngine(config);
		UdpTransport transport = new UdpTransport(new InetSocketAddress(loopback, quicPort), ReceiveMode.SINGLE);
		engine.setAcceptor(new WebTransportHandler(session -> {
			System.out.println("[server] session opened: path " + session.path() + ", authority " + session.authority()
				+ ", origin " + session.origin());
			WebTransportStream welcome = session.openStream(false, null);
			welcome.write("welcome".getBytes(StandardCharsets.UTF_8), 0, 7);
			welcome.finish();
			return new Session();
		}));

		StringBuilder hash = new StringBuilder();
		for (byte b : certificate.sha256())
			hash.append(hash.length() == 0 ? "" : ",").append(b & 0xFF);
		String page = new String(readAll(BrowserTestServer.class.getResourceAsStream("browser-test.html")), StandardCharsets.UTF_8)
			.replace("__PORT__", Integer.toString(quicPort)).replace("__HASH__", hash);
		HttpServer http = HttpServer.create(new InetSocketAddress(loopback, httpPort), 0);
		http.createContext("/", exchange -> reply(exchange, "text/html; charset=utf-8", page));
		http.createContext("/log", exchange -> {
			System.out.println("[page] " + new String(readAll(exchange.getRequestBody()), StandardCharsets.UTF_8));
			reply(exchange, "text/plain", "");
		});
		http.start();
		System.out.println("WebTransport on UDP port " + quicPort + ". Open http://localhost:" + httpPort + "/ in a browser.");

		ByteBuffer buffer = ByteBuffer.allocateDirect(65536);
		while (true) {
			SocketAddress from;
			while (true) {
				buffer.clear();
				from = transport.receive(buffer);
				if (from == null) break;
				buffer.flip();
				engine.receive(from, buffer, System.nanoTime());
			}
			engine.advance(System.nanoTime(), transport);
			Thread.sleep(1);
		}
	}

	private static byte[] readAll (InputStream in) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		byte[] chunk = new byte[4096];
		for (int n; (n = in.read(chunk)) > 0;)
			out.write(chunk, 0, n);
		return out.toByteArray();
	}

	private static void reply (HttpExchange exchange, String type, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", type);
		exchange.sendResponseHeaders(200, bytes.length == 0 ? -1 : bytes.length);
		if (bytes.length > 0) exchange.getResponseBody().write(bytes);
		exchange.close();
	}

	private static final class Session implements WebTransportSessionListener {
		@Override
		public WebTransportStreamListener onStreamOpened (WebTransportSession session, WebTransportStream stream) {
			if (stream.isBidirectional()) return new WebTransportStreamListener() {
				private final StringBuilder start = new StringBuilder();

				@Override
				public void onData (WebTransportStream s, byte[] data, int offset, int length) {
					if (start.length() < 8) start.append(new String(data, offset, Math.min(length, 8), StandardCharsets.ISO_8859_1));
					if (start.toString().startsWith("close me")) {
						session.close(42, "bye from server");
						return;
					}
					s.write(data, offset, length);
				}

				@Override
				public void onFinished (WebTransportStream s) {
					s.finish();
				}
			};
			return new WebTransportStreamListener() {
				private int count;

				@Override
				public void onData (WebTransportStream s, byte[] data, int offset, int length) {
					count += length;
				}

				@Override
				public void onFinished (WebTransportStream s) {
					byte[] answer = ("uni:" + count).getBytes(StandardCharsets.UTF_8);
					session.sendDatagram(answer, 0, answer.length);
				}
			};
		}

		@Override
		public void onDatagram (WebTransportSession session, byte[] data, int offset, int length) {
			session.sendDatagram(data, offset, length);
		}

		@Override
		public void onClosed (WebTransportSession session, EngineCloseReason reason) {
			System.out.println("[server] session closed: " + reason);
		}
	}
}

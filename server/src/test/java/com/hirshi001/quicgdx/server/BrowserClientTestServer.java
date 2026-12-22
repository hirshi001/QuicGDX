package com.hirshi001.quicgdx.server;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.hirshi001.quicgdx.CloseReason;
import com.hirshi001.quicgdx.ConnectionListener;
import com.hirshi001.quicgdx.QuicConnection;
import com.hirshi001.quicgdx.QuicStream;
import com.hirshi001.quicgdx.StreamListener;
import com.hirshi001.quicgdx.engine.SelfSignedCertificate;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * The server that the browser clients are tried against: a {@link NativeQuicServer} playing the part that
 * {@code BrowserScenario}, in the web module's tests, expects, and a plain HTTP server for the page that runs the scenario.
 * <p>
 * Arguments: the directory holding the compiled page, then optionally the QUIC port and the HTTP port.
 */
public final class BrowserClientTestServer {
	private BrowserClientTestServer () {
	}

	public static void main (String[] args) throws Exception {
		Path pages = Paths.get(args[0]).toAbsolutePath().normalize();
		int quicPort = args.length > 1 ? Integer.parseInt(args[1]) : 4433;
		int httpPort = args.length > 2 ? Integer.parseInt(args[2]) : 8080;
		// For a run with no one watching: how long the page has to finish, after which the program ends with a verdict.
		long secondsToFinish = args.length > 3 ? Long.parseLong(args[3]) : 0;
		AtomicInteger passed = new AtomicInteger(), failed = new AtomicInteger();
		AtomicBoolean done = new AtomicBoolean();

		// Browsers accept a certificate by its hash only if it is valid for no more than two weeks.
		SelfSignedCertificate certificate = SelfSignedCertificate.generate("127.0.0.1", 10);
		QuicServerConfig config = new QuicServerConfig(quicPort, certificate.certificatePem, certificate.privateKeyPem);
		config.bindAddress = "127.0.0.1";
		NativeQuicServer server = NativeQuicServer.create(config);
		server.start();
		server.setAcceptor(connection -> {
			System.out.println("[server] accepted a " + connection.protocol() + " connection");
			QuicStream welcome = connection.openStream(false, null);
			welcome.write("welcome".getBytes(StandardCharsets.UTF_8), 0, 7);
			welcome.finish();
			return new Client();
		});

		StringBuilder hash = new StringBuilder();
		for (byte b : certificate.sha256())
			hash.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
		String settings = "window.QUICGDX_TEST = {port: " + quicPort + ", hash: \"" + hash + "\"};\n";

		HttpServer http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), httpPort), 0);
		http.createContext("/settings.js", exchange -> reply(exchange, 200, "text/javascript", settings.getBytes(StandardCharsets.UTF_8)));
		http.createContext("/log", exchange -> {
			String line = new String(readAll(exchange.getRequestBody()), StandardCharsets.UTF_8);
			System.out.println("[page] " + line);
			if (line.startsWith("PASS")) passed.incrementAndGet();
			if (line.startsWith("FAIL")) failed.incrementAndGet();
			if (line.equals("DONE")) done.set(true);
			reply(exchange, 200, "text/plain", new byte[0]);
		});
		http.createContext("/", exchange -> {
			String name = exchange.getRequestURI().getPath();
			Path file = pages.resolve(name.equals("/") ? "index.html" : name.substring(1)).normalize();
			if (!file.startsWith(pages) || !Files.isRegularFile(file)) {
				reply(exchange, 404, "text/plain", "not found".getBytes(StandardCharsets.UTF_8));
				return;
			}
			String type = name.endsWith(".js") ? "text/javascript" : name.endsWith(".wasm") ? "application/wasm"
				: name.endsWith(".css") ? "text/css" : "text/html; charset=utf-8";
			reply(exchange, 200, type, Files.readAllBytes(file));
		});
		http.start();
		System.out.println("Serving " + pages + ". Open http://localhost:" + httpPort + "/ in a browser.");

		long deadline = System.nanoTime() + secondsToFinish * 1_000_000_000L;
		while (secondsToFinish == 0 || !done.get() && System.nanoTime() < deadline) {
			server.update();
			Thread.sleep(1);
		}
		// A moment for the last lines, which the page sends one by one, to arrive.
		Thread.sleep(500);
		boolean ok = done.get() && failed.get() == 0 && passed.get() > 0;
		System.out.println("[result] " + passed.get() + " passed, " + failed.get() + " failed"
			+ (done.get() ? "" : ", and the page did not finish in " + secondsToFinish + " seconds"));
		System.exit(ok ? 0 : 1);
	}

	private static byte[] readAll (InputStream in) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		byte[] chunk = new byte[4096];
		for (int n; (n = in.read(chunk)) > 0;)
			out.write(chunk, 0, n);
		return out.toByteArray();
	}

	private static void reply (HttpExchange exchange, int status, String type, byte[] body) throws IOException {
		exchange.getResponseHeaders().set("Content-Type", type);
		exchange.getResponseHeaders().set("Cache-Control", "no-store");
		exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
		if (body.length > 0) exchange.getResponseBody().write(body);
		exchange.close();
	}

	private static final class Client implements ConnectionListener {
		@Override
		public StreamListener onStreamOpened (QuicConnection connection, QuicStream stream) {
			if (stream.isBidirectional()) return new StreamListener() {
				private final StringBuilder start = new StringBuilder();
				private boolean handled;

				@Override
				public void onData (QuicStream s, byte[] data, int offset, int length) {
					if (handled) return;
					if (start.length() < 8) start.append(new String(data, offset, Math.min(length, 8), StandardCharsets.ISO_8859_1));
					if (start.toString().startsWith("close me")) {
						handled = true;
						connection.close(42, "bye from server");
					} else if (start.toString().startsWith("reset me")) {
						handled = true;
						s.reset(77);
						s.stopReading(78);
					} else {
						s.write(data, offset, length);
					}
				}

				@Override
				public void onFinished (QuicStream s) {
					s.finish();
				}
			};
			return new StreamListener() {
				private int count;

				@Override
				public void onData (QuicStream s, byte[] data, int offset, int length) {
					count += length;
				}

				@Override
				public void onFinished (QuicStream s) {
					byte[] answer = ("uni:" + count).getBytes(StandardCharsets.UTF_8);
					connection.sendDatagram(answer, 0, answer.length);
				}
			};
		}

		@Override
		public void onDatagram (QuicConnection connection, byte[] data, int offset, int length) {
			connection.sendDatagram(data, offset, length);
		}

		@Override
		public void onClosed (QuicConnection connection, CloseReason reason) {
			System.out.println("[server] connection closed: " + reason);
		}
	}
}

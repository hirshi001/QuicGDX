package com.hirshi001.quicgdx.examples.chat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import com.hirshi001.quicgdx.CloseReason;
import com.hirshi001.quicgdx.ConnectionListener;
import com.hirshi001.quicgdx.QuicConnection;
import com.hirshi001.quicgdx.QuicStream;
import com.hirshi001.quicgdx.StreamListener;
import com.hirshi001.quicgdx.engine.SelfSignedCertificate;
import com.hirshi001.quicgdx.server.NativeQuicServer;
import com.hirshi001.quicgdx.server.QuicServerConfig;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * The chat's server. Desktop clients reach it over QUIC and browsers over WebTransport, on the same port, and it does not
 * need to know which is which.
 * <p>
 * Arguments, both optional: the port for the chat, and the port of a plain web server that hands browsers the chat's page.
 */
public final class ChatServer implements ConnectionListener {
	/** Someone in the room. Kept as the connection's user object, so that it is at hand in every callback. */
	private static final class Member {
		final QuicConnection connection;
		QuicStream stream;
		String name;

		Member (QuicConnection connection) {
			this.connection = connection;
		}
	}

	private final List<Member> members = new ArrayList<>();

	public static void main (String[] args) throws Exception {
		int port = args.length > 0 ? Integer.parseInt(args[0]) : 7777;
		int pagePort = args.length > 1 ? Integer.parseInt(args[1]) : 8080;

		// A certificate made on the spot, which clients are told to recognise by its hash. A server with a domain name would
		// load a real certificate here, and its clients would need no hash. Browsers only accept a certificate by its hash if
		// it is valid for at most two weeks.
		SelfSignedCertificate certificate = SelfSignedCertificate.generate("127.0.0.1", 10);
		String hash = Messages.toHex(certificate.sha256());

		NativeQuicServer server = NativeQuicServer.create(new QuicServerConfig(port, certificate.certificatePem,
			certificate.privateKeyPem));
		ChatServer chat = new ChatServer();
		// Called for each client that connects. Returning null would turn the client away.
		server.setAcceptor(connection -> {
			connection.setUserObject(new Member(connection));
			return chat;
		});
		// Nothing can connect before this.
		server.start();

		System.out.println("Chat server on UDP port " + port + ".");
		System.out.println("Desktop client:  ./gradlew :examples:chatClient -q --console=plain --args=\"" + hash + " YourName\"");
		String pageDirectory = System.getProperty("chat.page");
		if (pageDirectory != null) {
			servePage(Paths.get(pageDirectory), pagePort, "window.CHAT = {port: " + port + ", certificateHash: \"" + hash + "\"};\n");
			System.out.println("Browser client:  http://localhost:" + pagePort + "/?name=YourName");
		}

		// A game server would do this once per tick. Every method of the listener below is called from inside update().
		while (true) {
			server.update();
			Thread.yield();
		}
	}

	// --- The chat ---

	@Override
	public StreamListener onStreamOpened (QuicConnection connection, QuicStream stream) {
		Member member = (Member)connection.getUserObject();
		// A client has one two-way stream; any other is refused.
		if (!stream.isBidirectional() || member.stream != null) return null;
		member.stream = stream;
		return new Messages.Reader() {
			@Override
			protected void onMessage (QuicStream from, String text) {
				if (member.name == null) {

					// The first message is the client's name.
					if (text.isEmpty()) member.name = "anonymous";
					else if (text.length() > 24) member.name = text.substring(0, 24);
					else member.name = text;

					members.add(member);
					toEveryone("* " + member.name + " joined, over " + connection.protocol() + ". " + members.size() + " here.");
				} else {
					toEveryone(member.name + ": " + text);
				}
			}
		};
	}

	@Override
	public void onDatagram (QuicConnection connection, byte[] data, int offset, int length) {
		// A ping, sent straight back.
		connection.sendDatagram(data, offset, length);
	}

	@Override
	public void onClosed (QuicConnection connection, CloseReason reason) {
		Member member = (Member)connection.getUserObject();
		if (members.remove(member)) toEveryone("* " + member.name + " left. " + members.size() + " here.");
	}

	private void toEveryone (String line) {
		System.out.println(line);
		for (Member member : members)
			if (member.connection.isConnected()) Messages.send(member.stream, line);
	}

	// --- The web page, which has nothing to do with the library ---

	private static void servePage (Path directory, int port, String settings) throws IOException {
		Path root = directory.toAbsolutePath().normalize();
		HttpServer http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
		http.createContext("/settings.js", exchange -> reply(exchange, 200, "text/javascript", settings.getBytes(StandardCharsets.UTF_8)));
		http.createContext("/", exchange -> {
			String name = exchange.getRequestURI().getPath();
			Path file = root.resolve(name.equals("/") ? "index.html" : name.substring(1)).normalize();
			if (!file.startsWith(root) || !Files.isRegularFile(file)) {
				reply(exchange, 404, "text/plain", "not found".getBytes(StandardCharsets.UTF_8));
				return;
			}
			reply(exchange, 200, name.endsWith(".js") ? "text/javascript" : "text/html; charset=utf-8", Files.readAllBytes(file));
		});
		http.start();
	}

	private static void reply (HttpExchange exchange, int status, String type, byte[] body) throws IOException {
		exchange.getResponseHeaders().set("Content-Type", type);
		exchange.getResponseHeaders().set("Cache-Control", "no-store");
		exchange.sendResponseHeaders(status, body.length);
		exchange.getResponseBody().write(body);
		exchange.close();
	}
}

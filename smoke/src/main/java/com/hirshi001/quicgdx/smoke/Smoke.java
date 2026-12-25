package com.hirshi001.quicgdx.smoke;

import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;

import com.hirshi001.quicgdx.CloseReason;
import com.hirshi001.quicgdx.ConnectOptions;
import com.hirshi001.quicgdx.ConnectionListener;
import com.hirshi001.quicgdx.Protocol;
import com.hirshi001.quicgdx.QuicConnection;
import com.hirshi001.quicgdx.QuicStream;
import com.hirshi001.quicgdx.StreamListener;
import com.hirshi001.quicgdx.client.NativeQuicClient;
import com.hirshi001.quicgdx.engine.EngineConnection;
import com.hirshi001.quicgdx.engine.EngineConnectionListener;
import com.hirshi001.quicgdx.engine.EngineStream;
import com.hirshi001.quicgdx.engine.EngineStreamListener;
import com.hirshi001.quicgdx.engine.NativeQuicEngine;
import com.hirshi001.quicgdx.engine.QuicEngineConfig;
import com.hirshi001.quicgdx.engine.SelfSignedCertificate;
import com.hirshi001.quicgdx.transport.DatagramBatch;
import com.hirshi001.quicgdx.transport.NativeUdp;
import com.hirshi001.quicgdx.transport.UdpTransport;

/**
 * Puts the client stack to work on the platform it is run on, with nothing but the library and Java: a server and a
 * client in this one process talk over UDP sockets on the loopback interface. Each step prints a line starting PASS or
 * FAIL, and the last line is DONE followed by how many of each there were.
 * <p>
 * It is for platforms where the unit tests cannot run. What they test, it does not test again: it is here to show that
 * the native libraries load and work, and that what the library asks of the platform's Java is there.
 */
public final class Smoke {
	private static final int STREAM_BYTES = 200_000;
	private static final long STEP_NANOS = 15_000_000_000L;

	private final PrintStream out;
	private int passed, failed;

	private Smoke (PrintStream out) {
		this.out = out;
	}

	/** Runs every step. Returns whether all passed. */
	public static boolean run (PrintStream out) {
		Smoke smoke = new Smoke(out);
		smoke.all();
		out.println("DONE " + smoke.passed + " passed, " + smoke.failed + " failed");
		return smoke.failed == 0 && smoke.passed > 0;
	}

	public static void main (String[] args) {
		boolean ok = run(System.out);
		System.out.flush();
		System.exit(ok ? 0 : 1);
	}

	private interface Step {
		/** Returns an empty string or a note on success, and throws on failure. */
		String run () throws Exception;
	}

	private void step (String name, Step step) {
		try {
			String note = step.run();
			passed++;
			out.println("PASS " + name + (note == null || note.isEmpty() ? "" : " (" + note + ")"));
		} catch (Throwable ex) {
			failed++;
			out.println("FAIL " + name + ": " + ex);
			ex.printStackTrace(out);
		}
	}

	private static void check (boolean condition, String otherwise) {
		if (!condition) throw new IllegalStateException(otherwise);
	}

	private void all () {
		out.println("java: " + System.getProperty("java.runtime.name") + " " + System.getProperty("java.vm.version") + ", "
			+ System.getProperty("os.name") + " " + System.getProperty("os.arch"));

		final SelfSignedCertificate[] certificate = new SelfSignedCertificate[1];
		step("the QUIC library loads and makes a certificate", () -> {
			certificate[0] = SelfSignedCertificate.generate("127.0.0.1", 1);
			check(certificate[0].sha256().length == 32, "no hash");
			return certificate[0].certificateDer().length + " bytes";
		});
		// Nothing else can be tried without it.
		if (certificate[0] == null) return;

		step("the transport's library says what it offers", () -> {
			int support = NativeUdp.support();
			return support == NativeUdp.BATCHED ? "receives batches in one system call"
				: support == NativeUdp.ONE_AT_A_TIME ? "receives one datagram a system call" : "not loaded: Java receives";
		});

		step("a datagram crosses between two sockets, received through Java", () -> crosses(false, false));
		step("a datagram crosses between two sockets, received through native code where there is any", () -> crosses(true, false));
		step("a socket bound to no address, as a client's is, sends and is answered", () -> crosses(false, true));
		step("streams and datagrams echo, receiving through Java", () -> echo(certificate[0], false, true));
		step("streams and datagrams echo, receiving through native code where there is any", () -> echo(certificate[0], true, true));
		step("a certificate is accepted through an authority given to the client", () -> echo(certificate[0], false, false));
		step("a certificate no authority vouches for is refused, using the system's authorities", () -> refused(certificate[0]));
	}

	/** A server that sends back whatever it is sent, on a socket of its own. */
	private static final class EchoServer {
		final NativeQuicEngine engine;
		final UdpTransport transport;
		private final DatagramBatch batch = new DatagramBatch(16, 1501);
		/** For saying how far things got when a step fails. */
		int datagrams, accepted, connected;
		String lastSender = "nobody";

		EchoServer (SelfSignedCertificate certificate, boolean nativeReceive) throws java.net.UnknownHostException {
			QuicEngineConfig config = new QuicEngineConfig();
			config.certificateChainPem = certificate.certificatePem;
			config.privateKeyPem = certificate.privateKeyPem;
			engine = new NativeQuicEngine(config);
			// By number: the loopback address Java gives is the IPv6 one on Android, which is not where the client connects.
			transport = new UdpTransport(new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 0), nativeReceive);
			engine.setAcceptor(connection -> {
				accepted++;
				return listener();
			});
		}

		private EngineConnectionListener listener () {
			return new EngineConnectionListener() {
				@Override
				public void onConnected (EngineConnection c) {
					connected++;
				}

				@Override
				public EngineStreamListener onStreamOpened (EngineConnection c, EngineStream stream) {
					return new EngineStreamListener() {
						@Override
						public void onData (EngineStream s, byte[] data, int offset, int length) {
							s.write(data, offset, length);
						}

						@Override
						public void onFinished (EngineStream s) {
							s.finish();
						}
					};
				}

				@Override
				public void onDatagram (EngineConnection c, byte[] data, int offset, int length) {
					c.sendDatagram(data, offset, length);
				}
			};
		}

		String progress () {
			return "the server got " + datagrams + " datagrams, the last from " + lastSender + ", was asked to accept " + accepted
				+ " connections and saw " + connected + " established";
		}

		/** In batches, as a server does, which is the receiving that native code can do. */
		void update () {
			while (transport.receive(batch) > 0) {
				for (int i = 0; i < batch.count; i++) {
					datagrams++;
					lastSender = String.valueOf(batch.addresses[i]);
					engine.receive(batch.addresses[i], batch.packets[i], System.nanoTime());
				}
			}
			engine.advance(System.nanoTime(), transport);
		}

		void dispose () {
			engine.dispose();
			transport.dispose();
		}
	}

	/** What the client is told. */
	private static final class Heard implements ConnectionListener, StreamListener {
		boolean connected, finished, intact = true;
		int streamBytes;
		String datagram;
		CloseReason closed;

		@Override
		public void onConnected (QuicConnection connection) {
			connected = true;
		}

		@Override
		public void onDatagram (QuicConnection connection, byte[] data, int offset, int length) {
			StringBuilder text = new StringBuilder();
			for (int i = 0; i < length; i++)
				text.append((char)(data[offset + i] & 0xFF));
			datagram = text.toString();
		}

		@Override
		public void onClosed (QuicConnection connection, CloseReason reason) {
			closed = reason;
		}

		@Override
		public void onData (QuicStream stream, byte[] data, int offset, int length) {
			for (int i = 0; i < length; i++)
				if (data[offset + i] != pattern(streamBytes + i)) intact = false;
			streamBytes += length;
		}

		@Override
		public void onFinished (QuicStream stream) {
			finished = true;
		}
	}

	private static byte pattern (int index) {
		return (byte)(index * 31 + (index >> 8));
	}

	private interface Until {
		boolean reached ();
	}

	/** Runs both ends until something has happened, or gives up. */
	private static void drive (EchoServer server, NativeQuicClient client, Heard heard, String waitingFor, Until until)
		throws InterruptedException {
		long deadline = System.nanoTime() + STEP_NANOS;
		while (!until.reached()) {
			server.update();
			client.update();
			if (System.nanoTime() > deadline)
				throw new IllegalStateException("timed out waiting for " + waitingFor + (heard.closed == null ? "" : "; closed: " + heard.closed)
					+ "; " + server.progress());
			Thread.sleep(1);
		}
	}

	private static ConnectOptions options (EchoServer server) {
		return new ConnectOptions("127.0.0.1", server.transport.localAddress().getPort());
	}

	/**
	 * @param nativeReceive how the server's socket is asked to receive
	 * @param byHash whether the client knows the certificate by its hash, or is given it as an authority to check against
	 */
	private static String echo (SelfSignedCertificate certificate, boolean nativeReceive, boolean byHash) throws Exception {
		EchoServer server = new EchoServer(certificate, nativeReceive);
		QuicEngineConfig clientConfig = new QuicEngineConfig();
		if (!byHash) clientConfig.trustedCertificates = new byte[][] {certificate.certificateDer()};
		NativeQuicClient client = new NativeQuicClient(clientConfig);
		try {
			Heard heard = new Heard();
			ConnectOptions options = options(server);
			if (byHash) options.serverCertificateHashes = new byte[][] {certificate.sha256()};
			QuicConnection connection = client.connect(options, heard);
			drive(server, client, heard, "the connection", () -> heard.connected || heard.closed != null);
			check(heard.connected, "not connected: " + heard.closed + "; " + server.progress());
			check(connection.protocol() == Protocol.QUIC, "protocol is " + connection.protocol());

			byte[] payload = new byte[STREAM_BYTES];
			for (int i = 0; i < payload.length; i++)
				payload[i] = pattern(i);
			QuicStream stream = connection.openStream(true, heard);
			stream.write(payload, 0, payload.length);
			stream.finish();
			drive(server, client, heard, "the stream to come back", () -> heard.finished || heard.closed != null);
			check(heard.finished, "the stream did not finish: " + heard.closed);
			check(heard.streamBytes == STREAM_BYTES, "got " + heard.streamBytes + " bytes of " + STREAM_BYTES);
			check(heard.intact, "the bytes that came back differ");

			check(connection.maxDatagramSize() >= 1000, "max datagram size is " + connection.maxDatagramSize());
			byte[] datagram = {'p', 'i', 'n', 'g'};
			check(connection.sendDatagram(datagram, 0, datagram.length), "the datagram was not taken");
			drive(server, client, heard, "the datagram to come back", () -> heard.datagram != null || heard.closed != null);
			check("ping".equals(heard.datagram), "the datagram came back as " + heard.datagram);

			connection.close(3, "done");
			drive(server, client, heard, "the close", () -> heard.closed != null);
			check(heard.closed.kind == CloseReason.Kind.APPLICATION && !heard.closed.byPeer, "closed: " + heard.closed);
			return received(nativeReceive, server.transport);
		} finally {
			client.dispose();
			server.dispose();
		}
	}

	private static String received (boolean nativeAsked, UdpTransport transport) {
		return !nativeAsked ? "" : transport.receivesNatively() ? "native code received" : "Java received: no native code, or no way to it";
	}

	/** The sockets alone, without QUIC: what is sent arrives whole, and says rightly who sent it. */
	private static String crosses (boolean nativeReceive, boolean fromAnyAddress) throws Exception {
		InetSocketAddress loopback = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
		UdpTransport from = new UdpTransport(fromAnyAddress ? new InetSocketAddress(0) : loopback, false);
		UdpTransport to = new UdpTransport(loopback, nativeReceive);
		try {
			ByteBuffer packet = ByteBuffer.allocateDirect(1500);
			for (int i = 0; i < 1200; i++)
				packet.put(pattern(i));
			packet.flip();
			from.send(to.localAddress(), packet);

			// A batch is what native code fills; the single receive is always Java's.
			DatagramBatch batch = new DatagramBatch(4, 1500);
			long deadline = System.nanoTime() + STEP_NANOS;
			while (to.receive(batch) == 0) {
				check(System.nanoTime() < deadline, "nothing arrived");
				Thread.sleep(1);
			}
			check(batch.count == 1, batch.count + " datagrams arrived");
			ByteBuffer got = batch.packets[0];
			SocketAddress sender = batch.addresses[0];
			check(got.remaining() == 1200, "got " + got.remaining() + " bytes of 1200");
			for (int i = 0; i < 1200; i++)
				check(got.get(got.position() + i) == pattern(i), "byte " + i + " differs");
			String said = sender + " (" + ((InetSocketAddress)sender).getAddress().getClass().getSimpleName() + ")";
			if (fromAnyAddress) {
				// Its own address is not known to it, but the port is, and an answer to where it is said to be must arrive.
				check(((InetSocketAddress)sender).getPort() == from.localAddress().getPort(), "sent from " + from.localAddress() + " but said to be from " + said);
				got.clear();
				got.put((byte)7).flip();
				to.send(sender, got);
				ByteBuffer answer = ByteBuffer.allocateDirect(1500);
				SocketAddress answerer = null;
				while (answerer == null) {
					answer.clear();
					answerer = from.receive(answer);
					if (answerer == null) {
						check(System.nanoTime() < deadline, "no answer arrived at " + from.localAddress() + ", sent to " + said);
						Thread.sleep(1);
					}
				}
				check(answerer.equals(to.localAddress()), "answered from " + to.localAddress() + " but said to be from " + answerer + " ("
					+ ((InetSocketAddress)answerer).getAddress().getClass().getSimpleName() + ")");
				return "seen as " + said;
			}
			check(sender.equals(from.localAddress()), "sent from " + from.localAddress() + " but said to be from " + said);
			return received(nativeReceive, to);
		} finally {
			from.dispose();
			to.dispose();
		}
	}

	/** Nothing vouches for the certificate, so a client left to the system's authorities must turn it down. */
	private static String refused (SelfSignedCertificate certificate) throws Exception {
		EchoServer server = new EchoServer(certificate, false);
		NativeQuicClient client = new NativeQuicClient();
		try {
			Heard heard = new Heard();
			client.connect(options(server), heard);
			drive(server, client, heard, "the refusal", () -> heard.connected || heard.closed != null);
			check(!heard.connected, "connected");
			check(heard.closed.kind == CloseReason.Kind.CONNECT_FAILED, "closed: " + heard.closed);
			// Refused, which is not the same as never having heard from the server at all.
			check(!heard.closed.message.contains("in time"), "closed: " + heard.closed + "; " + server.progress());
			return heard.closed.message;
		} finally {
			client.dispose();
			server.dispose();
		}
	}
}

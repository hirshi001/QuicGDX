package com.hirshi001.quicgdx.engine;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import com.hirshi001.quicgdx.transport.DatagramTransport;

/**
 * Measures what a server engine's {@code receive} and {@code advance} cost per tick with many connections, most of them
 * idle. Not a test: run it with {@code ./gradlew :quicengine:benchmark --args="connections"}.
 * <p>
 * One client engine holds every connection, and the two engines are joined in memory, so nothing but the engines is
 * measured. Time is virtual, a millisecond per tick.
 */
public final class EngineBenchmark {
	private EngineBenchmark () {
	}

	/** One end of an in-memory link. */
	private static final class Pipe implements DatagramTransport {
		final SocketAddress address;
		final ArrayDeque<byte[]> arrived = new ArrayDeque<>();
		Pipe other;

		Pipe (int port) {
			address = InetSocketAddress.createUnresolved("benchmark", port);
		}

		@Override
		public void send (SocketAddress to, ByteBuffer packet) {
			byte[] copy = new byte[packet.remaining()];
			packet.get(copy);
			other.arrived.add(copy);
		}

		@Override
		public SocketAddress receive (ByteBuffer packet) {
			byte[] next = arrived.poll();
			if (next == null) return null;
			packet.put(next);
			return other.address;
		}

		@Override
		public void dispose () {
		}
	}

	private static final ByteBuffer buffer = ByteBuffer.allocateDirect(65536);
	private static long now = System.nanoTime();

	/** Runs one engine for a tick, and returns how long that took. */
	private static long tick (QuicEngine engine, Pipe pipe) {
		long begin = System.nanoTime();
		while (true) {
			buffer.clear();
			SocketAddress from = pipe.receive(buffer);
			if (from == null) break;
			buffer.flip();
			engine.receive(from, buffer, now);
		}
		engine.advance(now, pipe);
		return System.nanoTime() - begin;
	}

	public static void main (String[] args) {
		int count = args.length > 0 ? Integer.parseInt(args[0]) : 4000;
		SelfSignedCertificate certificate = SelfSignedCertificate.generate("benchmark", 1);
		QuicEngineConfig serverConfig = new QuicEngineConfig();
		serverConfig.certificateChainPem = certificate.certificatePem;
		serverConfig.privateKeyPem = certificate.privateKeyPem;
		serverConfig.idleTimeoutMillis = 600_000;
		QuicEngineConfig clientConfig = new QuicEngineConfig();
		clientConfig.idleTimeoutMillis = 600_000;
		NativeQuicEngine server = new NativeQuicEngine(serverConfig);
		NativeQuicEngine client = new NativeQuicEngine(clientConfig);
		Pipe serverPipe = new Pipe(1), clientPipe = new Pipe(2);
		serverPipe.other = clientPipe;
		clientPipe.other = serverPipe;

		int[] datagrams = {0};
		server.setAcceptor(connection -> new EngineConnectionListener() {
			@Override
			public void onDatagram (EngineConnection c, byte[] data, int offset, int length) {
				datagrams[0]++;
				c.sendDatagram(data, offset, length);
			}
		});
		int[] connected = {0};
		List<EngineConnection> connections = new ArrayList<>();
		EngineConnectOptions options = new EngineConnectOptions("benchmark");
		options.serverCertificateHashes = new byte[][] {certificate.sha256()};
		while (connected[0] < count) {
			// A few hundred handshakes at a time.
			while (connections.size() < count && connections.size() - connected[0] < 200) {
				connections.add(client.connect(serverPipe.address, options, new EngineConnectionListener() {
					@Override
					public void onConnected (EngineConnection connection) {
						connected[0]++;
					}
				}, now));
			}
			now += 1_000_000;
			tick(client, clientPipe);
			tick(server, serverPipe);
		}
		// Let what follows a handshake die down.
		for (int i = 0; i < 1500; i++) {
			now += 1_000_000;
			tick(client, clientPipe);
			tick(server, serverPipe);
		}
		System.out.println(count + " connections, " + server.connectionCount() + " on the server");

		byte[] payload = new byte[32];
		for (int active : new int[] {0, 1, 10, 100}) {
			int perTick = count * active / 100;
			long best = Long.MAX_VALUE;
			int before = datagrams[0], ticks = 0, at = 0;
			// The best of several rounds, to leave out the compiler warming up and the collector.
			for (int round = 0; round < 8; round++) {
				long total = 0;
				for (int i = 0; i < 300; i++) {
					now += 1_000_000;
					for (int j = 0; j < perTick; j++)
						connections.get(at++ % count).sendDatagram(payload, 0, payload.length);
					tick(client, clientPipe);
					total += tick(server, serverPipe);
					ticks++;
				}
				best = Math.min(best, total / 300);
			}
			System.out.printf("%3d%% of connections active per tick: %8.1f us per server tick (%d datagrams echoed per tick)%n", active,
				best / 1000.0, (datagrams[0] - before) / ticks);
		}
		client.dispose();
		server.dispose();
	}
}

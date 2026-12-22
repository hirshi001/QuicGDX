package com.hirshi001.quicgdx.server;

import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import com.hirshi001.quicgdx.ConnectOptions;
import com.hirshi001.quicgdx.ConnectionListener;
import com.hirshi001.quicgdx.QuicConnection;
import com.hirshi001.quicgdx.QuicStream;
import com.hirshi001.quicgdx.SendBudget;
import com.hirshi001.quicgdx.SendScheduler;
import com.hirshi001.quicgdx.StreamListener;
import com.hirshi001.quicgdx.client.NativeQuicClient;
import com.hirshi001.quicgdx.engine.NativeQuicEngine;
import com.hirshi001.quicgdx.engine.QuicEngineConfig;
import com.hirshi001.quicgdx.engine.SelfSignedCertificate;
import com.hirshi001.quicgdx.transport.DatagramTransport;

/**
 * Measures what a {@link SendScheduler} costs a connection that is sending as fast as it can: time and memory allocated
 * per packet, with and without one. Not a test: run it with
 * {@code ./gradlew :server:schedulerBenchmark --args="megabytes busyStreams idleStreams"}.
 * <p>
 * A client and a server are joined in memory, and the client sends on some of its streams while the rest stay open with
 * nothing to send. Both ends run on the one thread, so the figures are for the two together; what a scheduler adds is the
 * difference from the first line.
 */
public final class SchedulerBenchmark {
	private SchedulerBenchmark () {
	}

	/** One end of an in-memory link, which reuses its packets so as not to allocate. */
	private static final class Pipe implements DatagramTransport {
		final SocketAddress address;
		final ArrayDeque<byte[]> arrived = new ArrayDeque<>();
		final ArrayDeque<Integer> lengths = new ArrayDeque<>();
		final ArrayDeque<byte[]> free = new ArrayDeque<>();
		Pipe other;
		int sent;

		Pipe (int port) {
			address = new InetSocketAddress("127.0.0.1", port);
		}

		@Override
		public void send (SocketAddress to, ByteBuffer packet) {
			byte[] copy = other.free.poll();
			if (copy == null) copy = new byte[2048];
			int length = packet.remaining();
			packet.get(copy, 0, length);
			other.arrived.add(copy);
			other.lengths.add(length);
			sent++;
		}

		@Override
		public SocketAddress receive (ByteBuffer packet) {
			byte[] next = arrived.poll();
			if (next == null) return null;
			packet.put(next, 0, lengths.poll());
			free.add(next);
			return other.address;
		}

		@Override
		public void dispose () {
		}
	}

	private static final com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean)ManagementFactory
		.getThreadMXBean();

	public static void main (String[] args) {
		int megabytes = args.length > 0 ? Integer.parseInt(args[0]) : 40;
		int busy = args.length > 1 ? Integer.parseInt(args[1]) : 8;
		int idle = args.length > 2 ? Integer.parseInt(args[2]) : 200;
		SelfSignedCertificate certificate = SelfSignedCertificate.generate("127.0.0.1", 1);
		QuicEngineConfig serverConfig = new QuicEngineConfig();
		serverConfig.certificateChainPem = certificate.certificatePem;
		serverConfig.privateKeyPem = certificate.privateKeyPem;
		// Room for every stream at once: the idle ones are never finished, and so never make way for others.
		serverConfig.maxStreams = idle + busy + 16;
		NativeQuicEngine serverEngine = new NativeQuicEngine(serverConfig);
		NativeQuicEngine clientEngine = new NativeQuicEngine(new QuicEngineConfig());
		Pipe serverPipe = new Pipe(1), clientPipe = new Pipe(2);
		serverPipe.other = clientPipe;
		clientPipe.other = serverPipe;
		NativeQuicServer server = new NativeQuicServer(serverEngine, serverPipe);
		NativeQuicClient client = new NativeQuicClient(clientEngine, clientPipe);

		long[] received = {0};
		StreamListener counting = new StreamListener() {
			@Override
			public void onData (QuicStream stream, byte[] data, int offset, int length) {
				received[0] += length;
			}
		};
		server.setAcceptor(connection -> new ConnectionListener() {
			@Override
			public StreamListener onStreamOpened (QuicConnection c, QuicStream stream) {
				return counting;
			}
		});
		server.start();
		boolean[] connected = {false};
		ConnectOptions options = new ConnectOptions("127.0.0.1", 1);
		options.serverCertificateHashes = new byte[][] {certificate.sha256()};
		QuicConnection connection = client.connect(options, new ConnectionListener() {
			@Override
			public void onConnected (QuicConnection c) {
				connected[0] = true;
			}
		});
		while (!connected[0]) {
			client.update();
			server.update();
		}
		// The idle streams first, so that the busy ones have the large numbers a long-lived connection's streams have.
		byte[] one = new byte[1];
		List<QuicStream> streams = new ArrayList<>();
		for (int i = 0; i < idle + busy; i++) {
			QuicStream stream = connection.openStream(false, null);
			stream.write(one, 0, 1);
			if (i >= idle) streams.add(stream);
			if (i % 50 == 49) for (int j = 0; j < 20; j++) {
				client.update();
				server.update();
			}
		}
		for (int j = 0; j < 200; j++) {
			client.update();
			server.update();
		}
		System.out.println(megabytes + " MB over " + busy + " streams, with " + idle + " more open and idle");

		int[] asked = {0};
		SendScheduler first = (c, ready, datagramWaiting, remaining) -> {
			asked[0]++;
			return SendBudget.of(ready.get(0));
		};
		SendScheduler shared = (c, ready, datagramWaiting, remaining) -> {
			asked[0]++;
			return SendBudget.of(150, ready.get(0));
		};
		String[] names = {"no scheduler", "one stream per packet", "150 bytes of each stream"};
		SendScheduler[] schedulers = {null, first, shared};
		byte[] block = new byte[16384];
		long goal = megabytes * 1024L * 1024L;
		double[] bestMicros = new double[3], bestBytes = new double[3], calls = new double[3];
		java.util.Arrays.fill(bestMicros, Double.MAX_VALUE);
		java.util.Arrays.fill(bestBytes, Double.MAX_VALUE);
		// Each in turn, several times over, taking the best: that leaves out the compiler warming up and the collector.
		for (int round = 0; round < 6; round++) {
			for (int mode = 0; mode < 3; mode++) {
				connection.setSendScheduler(schedulers[mode]);
				long target = received[0] + goal, written = 0;
				int packets = clientPipe.sent;
				asked[0] = 0;
				long allocated = threads.getThreadAllocatedBytes(Thread.currentThread().getId());
				long begin = System.nanoTime();
				while (received[0] < target) {
					if (System.nanoTime() - begin > 60_000_000_000L)
						throw new IllegalStateException("Nothing like enough arrived in a minute: " + (received[0] - target + goal));
					if (written < goal) {
						for (QuicStream stream : streams) {
							if (stream.bufferedBytes() < 65536) {
								stream.write(block, 0, block.length);
								written += block.length;
							}
						}
					}
					client.update();
					server.update();
				}
				long nanos = System.nanoTime() - begin;
				allocated = threads.getThreadAllocatedBytes(Thread.currentThread().getId()) - allocated;
				packets = clientPipe.sent - packets;
				// Whatever was written beyond the goal is let through before the next measurement.
				long until = System.nanoTime() + 300_000_000L;
				while (System.nanoTime() < until) {
					client.update();
					server.update();
				}
				bestMicros[mode] = Math.min(bestMicros[mode], nanos / 1000.0 / packets);
				bestBytes[mode] = Math.min(bestBytes[mode], (double)allocated / packets);
				calls[mode] = (double)asked[0] / packets;
			}
		}
		for (int mode = 0; mode < 3; mode++)
			System.out.printf("%-26s %6.2f us per packet  %7.1f bytes allocated per packet  %4.1f scheduler calls per packet%n",
				names[mode], bestMicros[mode], bestBytes[mode], calls[mode]);
		client.dispose();
		server.dispose();
		clientEngine.dispose();
		serverEngine.dispose();
	}
}

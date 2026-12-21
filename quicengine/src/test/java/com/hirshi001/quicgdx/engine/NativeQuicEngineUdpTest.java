package com.hirshi001.quicgdx.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.util.Random;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.hirshi001.quicgdx.transport.ReceiveMode;
import com.hirshi001.quicgdx.transport.UdpTransport;

/** The whole stack for real: two engines, two UDP sockets on the loopback interface, and the system clock. */
@Timeout(30)
class NativeQuicEngineUdpTest {
	private static final InetSocketAddress ANY_LOOPBACK_PORT = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

	private final ByteBuffer buffer = ByteBuffer.allocateDirect(65536);

	/** One pass of the loop an engine's owner runs. */
	private void drive (NativeQuicEngine engine, UdpTransport transport) {
		SocketAddress from;
		while ((from = transport.receive((ByteBuffer)buffer.clear())) != null) {
			buffer.flip();
			engine.receive(from, buffer, System.nanoTime());
		}
		engine.advance(System.nanoTime(), transport);
	}

	@Test
	void echoesAndClosesOverUdp () throws Exception {
		SelfSignedCertificate certificate = SelfSignedCertificate.generate("127.0.0.1", 1);
		QuicEngineConfig serverConfig = new QuicEngineConfig();
		serverConfig.certificateChainPem = certificate.certificatePem;
		serverConfig.privateKeyPem = certificate.privateKeyPem;
		QuicEngineConfig clientConfig = new QuicEngineConfig();
		// Checked the ordinary way: against an authority, and against the address connected to.
		clientConfig.trustedCertificates = new byte[][] {certificate.certificateDer()};

		NativeQuicEngine serverEngine = new NativeQuicEngine(serverConfig);
		NativeQuicEngine clientEngine = new NativeQuicEngine(clientConfig);
		UdpTransport serverTransport = new UdpTransport(ANY_LOOPBACK_PORT, ReceiveMode.SINGLE);
		UdpTransport clientTransport = new UdpTransport(ANY_LOOPBACK_PORT, ReceiveMode.SINGLE);
		try {
			Recorder serverSide = new Recorder();
			serverSide.echoStreams = true;
			serverEngine.setAcceptor(connection -> serverSide);

			Recorder clientSide = new Recorder();
			EngineConnection connection = clientEngine.connect(serverTransport.localAddress(),
				new EngineConnectOptions("127.0.0.1"), clientSide, System.nanoTime());
			byte[] payload = new byte[300_000];
			new Random(7).nextBytes(payload);
			Recorder.StreamRecord reply = new Recorder.StreamRecord();
			EngineStream stream = connection.openStream(true, reply);
			stream.write(payload, 0, payload.length);
			stream.finish();

			BooleanSupplier step = () -> {
				drive(serverEngine, serverTransport);
				drive(clientEngine, clientTransport);
				return true;
			};
			while (step.getAsBoolean() && !reply.finished)
				Thread.sleep(1);
			assertTrue(clientSide.connected);
			assertArrayEquals(payload, reply.data.toByteArray());

			connection.close(3, "finished");
			while (step.getAsBoolean() && serverSide.closed == null)
				Thread.sleep(1);
			assertEquals(EngineCloseReason.Kind.APPLICATION, serverSide.closed.kind);
			assertEquals(3, serverSide.closed.errorCode);
			assertEquals("finished", serverSide.closed.message);
		} finally {
			clientEngine.dispose();
			serverEngine.dispose();
			clientTransport.dispose();
			serverTransport.dispose();
		}
	}
}

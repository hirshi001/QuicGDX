package com.hirshi001.quicgdx.server;

import java.net.InetAddress;
import java.net.InetSocketAddress;

import com.badlogic.gdx.utils.Disposable;
import com.hirshi001.quicgdx.client.NativeQuicClient;
import com.hirshi001.quicgdx.engine.NativeQuicEngine;
import com.hirshi001.quicgdx.engine.QuicEngineConfig;
import com.hirshi001.quicgdx.transport.ReceiveMode;
import com.hirshi001.quicgdx.transport.UdpTransport;

/**
 * A {@link NativeQuicClient} whose socket is bound to the loopback address, for tests that talk to a server on this
 * machine.
 * <p>
 * A client made the ordinary way binds to every address, and some systems (macOS is one) will then now and again give it the
 * very port number that a server bound to the loopback address alone already has. The server's answers to that client
 * arrive at the server's own socket, and the client hears nothing. It cannot happen between machines, but with thousands of
 * connections made by the tests it happens often enough to fail one in a few dozen runs.
 */
final class LoopbackClient implements Disposable {
	final NativeQuicEngine engine = new NativeQuicEngine(new QuicEngineConfig());
	final UdpTransport transport = new UdpTransport(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), ReceiveMode.SINGLE);
	final NativeQuicClient client = new NativeQuicClient(engine, transport);

	@Override
	public void dispose () {
		client.dispose();
		engine.dispose();
		transport.dispose();
	}
}

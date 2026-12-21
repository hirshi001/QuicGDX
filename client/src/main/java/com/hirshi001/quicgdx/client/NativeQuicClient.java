package com.hirshi001.quicgdx.client;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;

import com.hirshi001.quicgdx.ConnectOptions;
import com.hirshi001.quicgdx.ConnectionListener;
import com.hirshi001.quicgdx.QuicClient;
import com.hirshi001.quicgdx.QuicConnection;
import com.hirshi001.quicgdx.engine.EngineConnectOptions;
import com.hirshi001.quicgdx.engine.NativeQuicEngine;
import com.hirshi001.quicgdx.engine.QuicEngine;
import com.hirshi001.quicgdx.engine.QuicEngineConfig;
import com.hirshi001.quicgdx.transport.DatagramTransport;
import com.hirshi001.quicgdx.transport.ReceiveMode;
import com.hirshi001.quicgdx.transport.UdpTransport;

/**
 * The {@link QuicClient} for desktop and Android. It connects over raw QUIC, and so only to servers made with this library,
 * using the native engine and a UDP socket.
 * <p>
 * Nothing happens except inside {@link #update()}, and no threads are used, so listeners are always called on the thread
 * that calls it. {@link #connect} looks the server's name up before it returns, which can take a moment for a name that is
 * not an IP address.
 */
public final class NativeQuicClient implements QuicClient {
	private final QuicEngine engine;
	private final DatagramTransport transport;
	private final boolean ownsParts;
	private final ByteBuffer buffer = ByteBuffer.allocateDirect(65536);
	private final ArrayList<QuicConnectionAdapter> connections = new ArrayList<>();
	/** Connections that failed before they began, whose listeners are told by the next update. */
	private final ArrayList<QuicConnectionAdapter> failed = new ArrayList<>();
	private final ArrayList<String> failures = new ArrayList<>();
	private boolean disposed;

	public NativeQuicClient () {
		this(new QuicEngineConfig());
	}

	/** @param config timeouts, limits and trusted certificate authorities; its certificate fields are not needed */
	public NativeQuicClient (QuicEngineConfig config) {
		engine = new NativeQuicEngine(config);
		try {
			transport = new UdpTransport(new InetSocketAddress(0), ReceiveMode.SINGLE);
		} catch (RuntimeException ex) {
			engine.dispose();
			throw ex;
		}
		ownsParts = true;
	}

	/**
	 * Runs on an engine and transport made elsewhere, which lets the client talk over something other than a UDP socket of
	 * its own. Neither is disposed with the client. The transport must not block in {@code receive}.
	 */
	public NativeQuicClient (QuicEngine engine, DatagramTransport transport) {
		this.engine = engine;
		this.transport = transport;
		ownsParts = false;
	}

	@Override
	public QuicConnection connect (ConnectOptions options, ConnectionListener listener) {
		if (disposed) throw new IllegalStateException("The client has been disposed");
		if (options.host == null || options.host.isEmpty()) throw new IllegalArgumentException("options.host must be set");
		QuicConnectionAdapter adapter = new QuicConnectionAdapter(null, listener);
		InetSocketAddress peer = new InetSocketAddress(options.host, options.port);
		if (peer.isUnresolved()) {
			failed.add(adapter);
			failures.add("The address of " + options.host + " could not be found");
			return adapter;
		}
		EngineConnectOptions engineOptions = new EngineConnectOptions(options.host);
		engineOptions.applicationProtocol = options.applicationProtocol;
		engineOptions.serverCertificateHashes = options.serverCertificateHashes;
		adapter.attach(engine.connect(peer, engineOptions, adapter, System.nanoTime()));
		connections.add(adapter);
		adapter.whenClosed( () -> connections.remove(adapter));
		return adapter;
	}

	@Override
	public void update () {
		if (disposed) return;
		while (!failed.isEmpty())
			failed.remove(0).fail(failures.remove(0));
		while (true) {
			buffer.clear();
			SocketAddress from = transport.receive(buffer);
			if (from == null) break;
			buffer.flip();
			engine.receive(from, buffer, System.nanoTime());
		}
		engine.advance(System.nanoTime(), transport);
	}

	/** Closes every connection, telling the servers and the listeners, and frees the client's socket and native memory. */
	@Override
	public void dispose () {
		if (disposed) return;
		disposed = true;
		for (QuicConnectionAdapter connection : new ArrayList<>(connections))
			connection.close(0, "");
		try {
			engine.advance(System.nanoTime(), transport);
		} finally {
			if (ownsParts) {
				engine.dispose();
				transport.dispose();
			}
		}
	}
}

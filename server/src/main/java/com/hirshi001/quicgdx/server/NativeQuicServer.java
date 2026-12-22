package com.hirshi001.quicgdx.server;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;

import com.hirshi001.quicgdx.ConnectionAcceptor;
import com.hirshi001.quicgdx.ConnectionListener;
import com.hirshi001.quicgdx.QuicConnection;
import com.hirshi001.quicgdx.client.QuicConnectionAdapter;
import com.hirshi001.quicgdx.engine.NativeQuicEngine;
import com.hirshi001.quicgdx.engine.QuicEngine;
import com.hirshi001.quicgdx.engine.QuicEngineConfig;
import com.hirshi001.quicgdx.transport.DatagramTransport;
import com.hirshi001.quicgdx.transport.UdpTransport;
import com.hirshi001.quicgdx.webtransport.WebTransportHandler;

/**
 * The {@link QuicServer}: the native QUIC engine on a UDP socket, accepting raw QUIC clients and, unless turned off,
 * WebTransport clients on the same port.
 * <p>
 * Make one with {@link #create(QuicServerConfig)}, then {@link #start()} it. After that nothing happens except inside
 * {@link #update()}, and no threads are used, so the acceptor and listeners are always called
 * on the thread that calls it. For a server that runs itself, see {@link EventLoopQuicServer}.
 */
public final class NativeQuicServer implements QuicServer {
	private final QuicEngine engine;
	final DatagramTransport transport;
	/** Whether the engine and transport were made for this server, and so are disposed with it. */
	private final boolean ownsParts;
	private final boolean webTransport;
	private boolean started;
	private final ByteBuffer buffer = ByteBuffer.allocateDirect(65536);

	private ConnectionAcceptor acceptor;
	private final ArrayList<QuicConnection> connections = new ArrayList<>();
	private final ArrayList<WebTransportConnection> closing = new ArrayList<>();
	private boolean disposed;
	private long nextUpdateNanos = Long.MAX_VALUE;
	private Runnable wakeListener;
	/** Told of each connection that ends. For a server that runs several of these. */
	java.util.function.Consumer<QuicConnection> whenRemoved;

	/**
	 * Makes a server with a native QUIC engine and a UDP socket of its own, both of which are disposed with it. The socket
	 * is bound here, so {@link #port()} is known at once, but clients get no answer until the server is
	 * {@linkplain #start() started}.
	 * @throws IllegalArgumentException if the configuration has no certificate or private key
	 * @throws RuntimeException if the socket cannot be bound, such as when the port is in use
	 */
	public static NativeQuicServer create (QuicServerConfig config) {
		if (config.certificateChainPem == null || config.privateKeyPem == null)
			throw new IllegalArgumentException("A server needs a certificate and its private key");

		QuicEngine engine = new NativeQuicEngine(engineConfig(config));
		try {
			DatagramTransport transport = new UdpTransport(config.bindAddress == null ? new InetSocketAddress(config.port)
				: new InetSocketAddress(config.bindAddress, config.port));
			return new NativeQuicServer(engine, transport, true, config.webTransport);
		} catch (RuntimeException ex) {
			engine.dispose();
			throw ex;
		}
	}

	/** The engine's settings for a server with these. */
	static QuicEngineConfig engineConfig (QuicServerConfig config) {
		QuicEngineConfig engineConfig = new QuicEngineConfig();
		engineConfig.certificateChainPem = config.certificateChainPem;
		engineConfig.privateKeyPem = config.privateKeyPem;
		engineConfig.idleTimeoutMillis = config.idleTimeoutMillis;
		engineConfig.maxPacketSize = config.maxPacketSize;
		engineConfig.applicationProtocols = config.webTransport
			? new String[] {config.applicationProtocol, WebTransportHandler.PROTOCOL} : new String[] {config.applicationProtocol};
		return engineConfig;
	}

	/**
	 * Runs on an engine and transport made elsewhere, which lets the server listen on something other than a UDP socket of
	 * its own. Neither is disposed with the server. The engine must have a certificate, and to serve WebTransport must
	 * accept the application protocol {@link WebTransportHandler#PROTOCOL}; the server takes over its acceptor when it is
	 * started. The transport must not block in {@code receive}.
	 */
	public NativeQuicServer (QuicEngine engine, DatagramTransport transport) {
		this(engine, transport, false, true);
	}

	/**
	 * Runs on an engine and transport made elsewhere, with a say in the details.
	 * @param ownsParts whether disposing the server also disposes the engine and the transport
	 * @param webTransport whether browsers are served. The engine must then accept the application protocol
	 *           {@link WebTransportHandler#PROTOCOL}; when false, clients that negotiated it are refused.
	 */
	public NativeQuicServer (QuicEngine engine, DatagramTransport transport, boolean ownsParts, boolean webTransport) {
		this.engine = engine;
		this.transport = transport;
		this.ownsParts = ownsParts;
		this.webTransport = webTransport;
	}

	/** Begins accepting clients, by taking over the engine's acceptor. */
	@Override
	public void start () {
		if (disposed) throw new IllegalStateException("The server was disposed");
		if (started) throw new IllegalStateException("The server was already started");
		install();
		started = true;
	}

	private void install () {
		// Only a server that accepts browsers needs the part that speaks HTTP/3 to them.
		WebTransportHandler handler = !webTransport ? null : new WebTransportHandler(session -> {
			ConnectionAcceptor current = acceptor;
			if (current == null) return null;
			WebTransportConnection connection = new WebTransportConnection(this, session);
			connection.listener = current.accept(connection);
			if (connection.listener == null) return null;
			connections.add(connection);
			return connection;
		});
		engine.setAcceptor(engineConnection -> {
			if (WebTransportHandler.PROTOCOL.equals(engineConnection.applicationProtocol()))
				return handler == null ? null : handler.accept(engineConnection);
			ConnectionAcceptor current = acceptor;
			if (current == null) return null;
			QuicConnectionAdapter connection = new QuicConnectionAdapter(engineConnection, null);
			ConnectionListener listener = current.accept(connection);
			if (listener == null) return null;
			connection.setListener(listener);
			connections.add(connection);
			connection.whenClosed( () -> removed(connection));
			return connection;
		});
	}

	/** The UDP port the server is listening on, or -1 if it was given a transport of another kind. */
	public int port () {
		return transport instanceof UdpTransport ? ((UdpTransport)transport).localAddress().getPort() : -1;
	}

	/** How many clients are connected. */
	public int connectionCount () {
		return connections.size();
	}

	void closeLater (WebTransportConnection connection) {
		closing.add(connection);
		if (wakeListener != null) wakeListener.run();
	}

	/**
	 * When {@link #update()} next has something to do even if nothing arrives, as {@link System#nanoTime()} would say, or
	 * {@link Long#MAX_VALUE} for never. For a caller that would rather sleep than call {@code update()} every tick; see
	 * {@link #setWakeListener}.
	 */
	public long nextUpdateNanos () {
		return closing.isEmpty() ? nextUpdateNanos : System.nanoTime();
	}

	/**
	 * Sets something to be told when the server is given work between updates, such as a write to a stream, so that a
	 * caller sleeping until {@link #nextUpdateNanos()} knows to call {@link #update()} sooner. It is called on the thread
	 * that did the work, possibly many times before the next update, and must not call back into the server. This takes
	 * over the engine's own wake listener. May be null.
	 */
	public void setWakeListener (Runnable listener) {
		wakeListener = listener;
		engine.setWakeListener(listener);
	}

	void closed (WebTransportConnection connection) {
		removed(connection);
	}

	private void removed (QuicConnection connection) {
		connections.remove(connection);
		if (whenRemoved != null) whenRemoved.accept(connection);
	}

	@Override
	public void setAcceptor (ConnectionAcceptor acceptor) {
		this.acceptor = acceptor;
	}

	@Override
	public void update () {
		if (disposed) return;
		if (!started) throw new IllegalStateException("The server has not been started");
		closeWebTransportConnections();
		while (true) {
			buffer.clear();
			SocketAddress from = transport.receive(buffer);
			if (from == null) break;
			buffer.flip();
			engine.receive(from, buffer, System.nanoTime());
		}
		nextUpdateNanos = engine.advance(System.nanoTime(), transport);
	}

	private void closeWebTransportConnections () {
		while (!closing.isEmpty()) {
			WebTransportConnection connection = closing.remove(closing.size() - 1);
			connection.session.close(connection.closeErrorCode, connection.closeMessage);
		}
	}

	/** Closes every connection, telling the clients and the listeners, and frees the server's socket and native memory. */
	@Override
	public void dispose () {
		if (disposed) return;
		disposed = true;
		for (QuicConnection connection : new ArrayList<>(connections))
			connection.close(0, "server closed");
		try {
			closeWebTransportConnections();
			// A WebTransport client is left to close its own connection, but there is no later now.
			if (started) engine.advance(System.nanoTime(), transport);
		} finally {
			if (ownsParts) {
				engine.dispose();
				transport.dispose();
			}
		}
	}
}

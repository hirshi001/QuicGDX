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
import com.hirshi001.quicgdx.transport.ReceiveMode;
import com.hirshi001.quicgdx.transport.UdpTransport;
import com.hirshi001.quicgdx.webtransport.WebTransportHandler;

/**
 * The {@link QuicServer}: the native QUIC engine on a UDP socket, accepting raw QUIC clients and, unless turned off,
 * WebTransport clients on the same port.
 * <p>
 * Nothing happens except inside {@link #update()}, and no threads are used, so the acceptor and listeners are always called
 * on the thread that calls it.
 */
public final class NativeQuicServer implements QuicServer {
	private final QuicEngine engine;
	private final DatagramTransport transport;
	private final boolean ownsParts;
	private final ByteBuffer buffer = ByteBuffer.allocateDirect(65536);

	private ConnectionAcceptor acceptor;
	private final ArrayList<QuicConnection> connections = new ArrayList<>();
	private final ArrayList<WebTransportConnection> closing = new ArrayList<>();
	private boolean disposed;

	public NativeQuicServer (QuicServerConfig config) {
		if (config.certificateChainPem == null || config.privateKeyPem == null)
			throw new IllegalArgumentException("A server needs a certificate and its private key");
		QuicEngineConfig engineConfig = new QuicEngineConfig();
		engineConfig.certificateChainPem = config.certificateChainPem;
		engineConfig.privateKeyPem = config.privateKeyPem;
		engineConfig.idleTimeoutMillis = config.idleTimeoutMillis;
		engineConfig.applicationProtocols = config.webTransport
			? new String[] {config.applicationProtocol, WebTransportHandler.PROTOCOL} : new String[] {config.applicationProtocol};
		engine = new NativeQuicEngine(engineConfig);
		try {
			transport = new UdpTransport(config.bindAddress == null ? new InetSocketAddress(config.port)
				: new InetSocketAddress(config.bindAddress, config.port), ReceiveMode.SINGLE);
		} catch (RuntimeException ex) {
			engine.dispose();
			throw ex;
		}
		ownsParts = true;
		install(config.webTransport);
	}

	/**
	 * Runs on an engine and transport made elsewhere, which lets the server listen on something other than a UDP socket of
	 * its own. Neither is disposed with the server. The engine must have a certificate, and to serve WebTransport must
	 * accept the application protocol {@link WebTransportHandler#PROTOCOL}; the server takes over its acceptor. The transport
	 * must not block in {@code receive}.
	 */
	public NativeQuicServer (QuicEngine engine, DatagramTransport transport) {
		this.engine = engine;
		this.transport = transport;
		ownsParts = false;
		install(true);
	}

	private void install (boolean webTransport) {
		WebTransportHandler handler = new WebTransportHandler(session -> {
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
				return webTransport ? handler.accept(engineConnection) : null;
			ConnectionAcceptor current = acceptor;
			if (current == null) return null;
			QuicConnectionAdapter connection = new QuicConnectionAdapter(engineConnection, null);
			ConnectionListener listener = current.accept(connection);
			if (listener == null) return null;
			connection.setListener(listener);
			connections.add(connection);
			connection.whenClosed( () -> connections.remove(connection));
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
	}

	void closed (WebTransportConnection connection) {
		connections.remove(connection);
	}

	@Override
	public void setAcceptor (ConnectionAcceptor acceptor) {
		this.acceptor = acceptor;
	}

	@Override
	public void update () {
		if (disposed) return;
		closeWebTransportConnections();
		while (true) {
			buffer.clear();
			SocketAddress from = transport.receive(buffer);
			if (from == null) break;
			buffer.flip();
			engine.receive(from, buffer, System.nanoTime());
		}
		engine.advance(System.nanoTime(), transport);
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
		for (QuicConnection connection : new ArrayList<>(connections))
			connection.close(0, "server closed");
		disposed = true;
		try {
			closeWebTransportConnections();
			// A WebTransport client is left to close its own connection, but there is no later now.
			engine.advance(System.nanoTime(), transport);
		} finally {
			if (ownsParts) {
				engine.dispose();
				transport.dispose();
			}
		}
	}
}

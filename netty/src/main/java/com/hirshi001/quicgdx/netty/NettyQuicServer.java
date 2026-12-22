package com.hirshi001.quicgdx.netty;

import java.net.InetSocketAddress;

import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.socket.DatagramChannel;
import io.netty.util.concurrent.Promise;

import com.hirshi001.quicgdx.ConnectionAcceptor;
import com.hirshi001.quicgdx.engine.NativeQuicEngine;
import com.hirshi001.quicgdx.engine.QuicEngineConfig;
import com.hirshi001.quicgdx.server.NativeQuicServer;
import com.hirshi001.quicgdx.server.QuicServer;
import com.hirshi001.quicgdx.server.QuicServerConfig;
import com.hirshi001.quicgdx.webtransport.WebTransportHandler;

/**
 * A {@link QuicServer} on a Netty datagram channel, accepting raw QUIC clients and, unless turned off, WebTransport
 * clients on the same port.
 * <p>
 * It runs on one event loop, the channel's, which is its only thread: the acceptor and every listener are called there, and
 * connections and streams may be used only there. From any other thread, go through
 * {@link #eventLoop()}{@code .execute(...)}. There is nothing to call regularly; {@link #update()} does nothing.
 */
public final class NettyQuicServer implements QuicServer {
	private final NativeQuicEngine engine;
	private final NativeQuicServer server;
	private final NettyDriver driver;
	private final Channel channel;
	private boolean started;
	private boolean disposed;

	/**
	 * Makes a server on one of a group's event loops, and binds its UDP socket. Clients get no answer until it is
	 * {@linkplain #start() started}.
	 * @param channelType the kind of channel that goes with the group, such as {@code NioDatagramChannel.class}
	 * @throws IllegalArgumentException if the configuration has no certificate or private key
	 * @throws RuntimeException if the socket cannot be bound, such as when the port is in use
	 */
	public static NettyQuicServer create (QuicServerConfig config, EventLoopGroup group,
		Class<? extends DatagramChannel> channelType) {
		return create(config, new Bootstrap().group(group).channel(channelType));
	}

	/**
	 * As {@link #create(QuicServerConfig, EventLoopGroup, Class)}, on a channel made by a bootstrap, which can carry
	 * channel options. The bootstrap needs its group and channel type set; its handler is replaced, and it is not changed.
	 * Must not be called from an event loop, since it waits for the socket to be bound.
	 */
	public static NettyQuicServer create (QuicServerConfig config, Bootstrap bootstrap) {
		if (config.certificateChainPem == null || config.privateKeyPem == null)
			throw new IllegalArgumentException("A server needs a certificate and its private key");
		QuicEngineConfig engineConfig = new QuicEngineConfig();
		engineConfig.certificateChainPem = config.certificateChainPem;
		engineConfig.privateKeyPem = config.privateKeyPem;
		engineConfig.idleTimeoutMillis = config.idleTimeoutMillis;
		engineConfig.applicationProtocols = config.webTransport
			? new String[] {config.applicationProtocol, WebTransportHandler.PROTOCOL} : new String[] {config.applicationProtocol};
		NativeQuicEngine engine = new NativeQuicEngine(engineConfig);
		try {
			NettyDriver driver = new NettyDriver();
			Channel channel = Netty.bind(bootstrap, driver, config.bindAddress == null ? new InetSocketAddress(config.port)
				: new InetSocketAddress(config.bindAddress, config.port));
			return new NettyQuicServer(engine, driver, channel, config.webTransport);
		} catch (RuntimeException ex) {
			engine.dispose();
			throw ex;
		}
	}

	private NettyQuicServer (NativeQuicEngine engine, NettyDriver driver, Channel channel, boolean webTransport) {
		this.engine = engine;
		this.driver = driver;
		this.channel = channel;
		server = new NativeQuicServer(engine, driver, false, webTransport);
		server.setWakeListener(driver::wake);
		driver.drive(server::update, server::nextUpdateNanos);
	}

	/** The server's thread. Everything done to its connections from outside their listeners must be done here. */
	public EventLoop eventLoop () {
		return channel.eventLoop();
	}

	/** The channel the server listens on. Closing it stops the server as abruptly as a lost network would. */
	public Channel channel () {
		return channel;
	}

	/** The UDP port the server is listening on. */
	public int port () {
		return ((InetSocketAddress)channel.localAddress()).getPort();
	}

	/** How many clients are connected. Called on the event loop. */
	public int connectionCount () {
		return server.connectionCount();
	}

	/** {@inheritDoc} The acceptor is called on the event loop. May be called from any thread. */
	@Override
	public void setAcceptor (ConnectionAcceptor acceptor) {
		Netty.run(channel.eventLoop(), () -> server.setAcceptor(acceptor));
	}

	/** Begins accepting clients. May be called from any thread. */
	@Override
	public synchronized void start () {
		if (disposed) throw new IllegalStateException("The server was disposed");
		if (started) throw new IllegalStateException("The server was already started");
		started = true;
		Netty.run(channel.eventLoop(), () -> {
			server.start();
			driver.setRunning(true);
		});
	}

	/** Does nothing: the event loop does the server's work as it comes. */
	@Override
	public void update () {
	}

	/**
	 * Closes every connection, telling the clients and the listeners, then closes the channel and frees native memory. The
	 * event loop group is the caller's, and is left running. May be called from any thread; from one that is not the event
	 * loop it returns once all of that is done.
	 */
	@Override
	public synchronized void dispose () {
		if (disposed) return;
		disposed = true;
		// Completed once the last of it, freeing the engine, is done.
		Promise<Void> done = channel.eventLoop().newPromise();
		Netty.run(channel.eventLoop(), () -> {
			driver.setRunning(false);
			try {
				server.dispose();
				driver.flush();
			} finally {
				// Closing waits its turn behind the farewells just written.
				channel.close().addListener(closed -> {
					engine.dispose();
					done.setSuccess(null);
				});
			}
		});
		if (!channel.eventLoop().inEventLoop()) done.syncUninterruptibly();
	}
}

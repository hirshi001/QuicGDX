package com.hirshi001.quicgdx.netty;

import java.net.InetSocketAddress;
import java.net.SocketAddress;

import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.socket.DatagramChannel;
import io.netty.util.concurrent.Promise;

import com.hirshi001.quicgdx.ConnectOptions;
import com.hirshi001.quicgdx.ConnectionListener;
import com.hirshi001.quicgdx.QuicClient;
import com.hirshi001.quicgdx.QuicConnection;
import com.hirshi001.quicgdx.client.NativeQuicClient;
import com.hirshi001.quicgdx.engine.NativeQuicEngine;
import com.hirshi001.quicgdx.engine.QuicEngineConfig;

/**
 * A {@link QuicClient} on a Netty datagram channel, for raw QUIC connections.
 * <p>
 * It runs on one event loop, the channel's, which is its only thread: every listener is called there, and connections and
 * streams may be used only there. From any other thread, go through {@link #eventLoop()}{@code .execute(...)}. There is
 * nothing to call regularly; {@link #update()} does nothing.
 */
public final class NettyQuicClient implements QuicClient {
	private final NativeQuicEngine engine;
	private final NativeQuicClient client;
	private final NettyDriver driver;
	private final Channel channel;
	private boolean disposed;

	/**
	 * Makes a client on one of a group's event loops, with a UDP socket on any free port.
	 * @param channelType the kind of channel that goes with the group, such as {@code NioDatagramChannel.class}
	 */
	public static NettyQuicClient create (EventLoopGroup group, Class<? extends DatagramChannel> channelType) {
		return create(new QuicEngineConfig(), new Bootstrap().group(group).channel(channelType), new InetSocketAddress(0));
	}

	/**
	 * As {@link #create(EventLoopGroup, Class)}, with more of a say.
	 * @param config timeouts, limits and trusted certificate authorities; its certificate fields are not needed
	 * @param bootstrap makes the channel, and can carry channel options. It needs its group and channel type set; its
	 *           handler is replaced, and it is not changed.
	 * @param localAddress where to bind the socket
	 * @throws RuntimeException if the socket cannot be bound. Must not be called from an event loop, since it waits for
	 *            that.
	 */
	public static NettyQuicClient create (QuicEngineConfig config, Bootstrap bootstrap, SocketAddress localAddress) {
		NativeQuicEngine engine = new NativeQuicEngine(config);
		try {
			NettyDriver driver = new NettyDriver();
			Channel channel = Netty.bind(bootstrap, driver, localAddress);
			return new NettyQuicClient(engine, driver, channel);
		} catch (RuntimeException ex) {
			engine.dispose();
			throw ex;
		}
	}

	private NettyQuicClient (NativeQuicEngine engine, NettyDriver driver, Channel channel) {
		this.engine = engine;
		this.driver = driver;
		this.channel = channel;
		client = new NativeQuicClient(engine, driver);
		client.setWakeListener(driver::wake);
		driver.drive(client::update, client::nextUpdateNanos);
		Netty.run(channel.eventLoop(), () -> driver.setRunning(true));
	}

	/** The client's thread. Everything done to its connections from outside their listeners must be done here. */
	public EventLoop eventLoop () {
		return channel.eventLoop();
	}

	/** The channel the client talks through. */
	public Channel channel () {
		return channel;
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * May be called from any thread, but the connection it returns may be used only on the event loop, where the listener
	 * is called. Looking up the server's name is done on the event loop and holds it up meanwhile.
	 */
	@Override
	public QuicConnection connect (ConnectOptions options, ConnectionListener listener) {
		if (disposed) throw new IllegalStateException("The client has been disposed");
		return Netty.call(channel.eventLoop(), () -> client.connect(options, listener));
	}

	/** Does nothing: the event loop does the client's work as it comes. */
	@Override
	public void update () {
	}

	/**
	 * Closes every connection, telling the servers and the listeners, then closes the channel and frees native memory. The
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
				client.dispose();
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

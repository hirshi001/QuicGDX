package com.hirshi001.quicgdx.server;

import com.hirshi001.quicgdx.ConnectionAcceptor;
import com.hirshi001.quicgdx.engine.QuicEngine;
import com.hirshi001.quicgdx.transport.DatagramTransport;
import com.hirshi001.quicgdx.transport.TransportLoop;

/**
 * A {@link QuicServer} on a thread of its own, for a program with no loop to call {@code update()} from. The thread sleeps
 * until a packet arrives or the server has something due, so an idle server costs nothing.
 * <p>
 * The acceptor and every listener are called on that thread, and connections and streams may be used only there: inside
 * those calls, or from other threads through {@link #execute}. The thread runs, and keeps the program running, until the
 * server is disposed. For more than one thread, see {@link ShardedQuicServer}.
 */
public final class EventLoopQuicServer implements QuicServer {
	final NativeQuicServer server;
	private final TransportLoop loop;
	/** Run on the server's thread after each update. For a server that runs several of these. */
	Runnable afterUpdate;
	private final Object lock = new Object();
	private boolean started, disposed;
	private volatile int connectionCount;

	/**
	 * Makes a server with a native QUIC engine and a UDP socket of its own. The socket is bound here, so {@link #port()} is
	 * known at once, but clients get no answer until the server is {@linkplain #start() started}.
	 * @throws IllegalArgumentException if the configuration has no certificate or private key
	 * @throws RuntimeException if the socket cannot be bound, such as when the port is in use
	 */
	public static EventLoopQuicServer create (QuicServerConfig config) {
		return new EventLoopQuicServer(NativeQuicServer.create(config));
	}

	/**
	 * Runs on an engine and transport made elsewhere. How well the thread sleeps is up to the transport's
	 * {@link DatagramTransport#await await}: one that cannot tell when a datagram arrives is polled every millisecond.
	 * @param ownsParts whether disposing the server also disposes the engine and the transport
	 * @param webTransport whether browsers are served
	 */
	public EventLoopQuicServer (QuicEngine engine, DatagramTransport transport, boolean ownsParts, boolean webTransport) {
		this(new NativeQuicServer(engine, transport, ownsParts, webTransport), null);
	}

	private EventLoopQuicServer (NativeQuicServer server) {
		this(server, null);
	}

	/** @param threadName what to call the thread, or null to name it after the port */
	EventLoopQuicServer (NativeQuicServer server, String threadName) {
		this.server = server;
		int port = server.port();
		if (threadName == null) threadName = port < 0 ? "QuicGdx-Server" : "QuicGdx-Server-" + port;
		loop = new TransportLoop(threadName, server.transport, () -> {
			try {
				server.update();
			} finally {
				connectionCount = server.connectionCount();
				if (afterUpdate != null) afterUpdate.run();
			}
		}, server::nextUpdateNanos, () -> {
			// The connections are closed on the thread they have always been used on.
			try {
				server.dispose();
			} finally {
				connectionCount = 0;
			}
		}, false);
	}

	/** Whether the caller is on the server's thread. */
	boolean inLoop () {
		return loop.inLoop();
	}

	Thread thread () {
		return loop.thread();
	}

	/** Tells the thread to end, without waiting for it to. {@link #dispose()} is still to be called. */
	void stopSoon () {
		loop.stopSoon();
	}

	/**
	 * Sets what happens to incoming connections. Until an acceptor is set, and whenever it is null, they are refused. The
	 * acceptor is called on the server's thread.
	 */
	@Override
	public void setAcceptor (ConnectionAcceptor acceptor) {
		synchronized (lock) {
			if (!started)
				server.setAcceptor(acceptor);
			else
				loop.execute( () -> server.setAcceptor(acceptor));
		}
	}

	/** Starts the server's thread, which begins accepting clients. */
	@Override
	public void start () {
		synchronized (lock) {
			if (disposed) throw new IllegalStateException("The server was disposed");
			if (started) throw new IllegalStateException("The server was already started");
			server.start();
			started = true;
			loop.start();
		}
	}

	/**
	 * Runs a task on the server's thread, soon, where it may use the server's connections. From any thread.
	 * @return false if the server has not been started or has been disposed, when the task is not run
	 */
	public boolean execute (Runnable task) {
		synchronized (lock) {
			if (!started || disposed) return false;
		}
		return loop.execute(task);
	}

	/** Does nothing: the server's thread does its work as it comes. */
	@Override
	public void update () {
	}

	/** The UDP port the server is listening on, or -1 if it was given a transport of another kind. */
	public int port () {
		return server.port();
	}

	/** How many clients are connected, as of the last time the server's thread looked. */
	public int connectionCount () {
		return connectionCount;
	}

	/**
	 * Closes every connection, telling the clients and the listeners on the server's thread, then stops the thread and
	 * frees the server's socket and native memory. From another thread this returns once all of that is done. From the
	 * server's own thread, as in a listener, it returns at once and the rest follows when the listener has returned.
	 */
	@Override
	public void dispose () {
		boolean first, wasStarted;
		synchronized (lock) {
			first = !disposed;
			disposed = true;
			wasStarted = started;
		}
		if (!wasStarted) {
			if (first) server.dispose();
		} else if (loop.inLoop()) {
			loop.stopSoon();
		} else {
			loop.stop();
		}
	}
}

package com.hirshi001.quicgdx.server;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.locks.LockSupport;

import com.badlogic.gdx.utils.Disposable;
import com.hirshi001.quicgdx.ConnectionAcceptor;
import com.hirshi001.quicgdx.ConnectionListener;
import com.hirshi001.quicgdx.QuicConnection;
import com.hirshi001.quicgdx.engine.NativeQuicEngine;
import com.hirshi001.quicgdx.engine.QuicEngine;
import com.hirshi001.quicgdx.engine.QuicEngineConfig;
import com.hirshi001.quicgdx.transport.DatagramTransport;
import com.hirshi001.quicgdx.transport.UdpTransport;
import com.hirshi001.quicgdx.webtransport.WebTransportHandler;

/**
 * A server that spreads its connections over several threads, to use more than one processor. It is several
 * {@link NativeQuicServer}s, called shards, behind one UDP port: each has a thread of its own, and every connection
 * belongs to one shard for its whole life.
 * <p>
 * Unlike {@link NativeQuicServer} this has no {@code update()}; its threads do that. So the rules differ:
 * <ul>
 * <li>The acceptor and every listener are called on the thread of the shard the connection belongs to. Two connections may
 * be on different threads, so the acceptor, and anything listeners share, must be safe to use from several threads at
 * once.</li>
 * <li>A connection and its streams may be used only on that connection's thread: inside its own callbacks, or in a task
 * given to {@link #execute(QuicConnection, Runnable)}. To send something to a connection from the callback of another, or
 * from any other thread, use {@code execute}.</li>
 * </ul>
 * Which shard a new connection lands on is, in effect, random. The number of shards can be
 * {@linkplain #setShardCount(int) changed} while the server runs.
 */
public final class ShardedQuicServer implements Disposable {
	/** The most shards there can be, which is as many as a Connection ID can name. */
	public static final int MAX_SHARDS = 256;
	/** How many datagrams may wait for a shard that is busy. More than that are dropped, as a network would. */
	private static final int QUEUE_CAPACITY = 8192;
	/** The longest a shard sleeps when it has nothing to do, in case something it was not told of needs doing. */
	private static final long MAX_SLEEP_NANOS = 10_000_000;

	private final UdpTransport socket;
	private final ConnectionIdHandler connectionIds;
	private final ConcurrentHashMap<QuicConnection, Shard> owners = new ConcurrentHashMap<>();

	// What a shard's engine is made from.
	private final String certificateChainPem, privateKeyPem;
	private final String[] applicationProtocols;
	private final long idleTimeoutMillis;
	private final boolean webTransport;

	/** Guards changes to which shards there are. Never held while waiting for a thread. */
	private final Object shardLock = new Object();
	/**
	 * The shards by number. The first {@link #activeCount} take new connections. Any after those are retiring: each keeps
	 * the connections it has, and goes once they have. The array is replaced, never changed, so that it can be read freely.
	 */
	private volatile Shard[] shards = {};
	private volatile int activeCount;

	private volatile ConnectionAcceptor acceptor;
	private volatile boolean started;
	private volatile boolean stopping;
	private boolean disposed;

	/**
	 * Makes a server of {@code shardCount} shards and binds its UDP socket. Clients get no answer until it is
	 * {@linkplain #start() started}.
	 * @param shardCount how many threads to spread connections over, from 1 to {@link #MAX_SHARDS}. The number of
	 *           processors is a reasonable most.
	 * @throws IllegalArgumentException if the configuration has no certificate or private key
	 * @throws RuntimeException if the socket cannot be bound, such as when the port is in use
	 */
	public static ShardedQuicServer create (QuicServerConfig config, int shardCount) {
		return new ShardedQuicServer(config, shardCount, new DefaultConnectionIdHandler());
	}

	/** As {@link #create(QuicServerConfig, int)}, with a say in how Connection IDs name their shards. */
	public static ShardedQuicServer create (QuicServerConfig config, int shardCount, ConnectionIdHandler connectionIds) {
		if (connectionIds == null) throw new IllegalArgumentException("connectionIds is null");
		return new ShardedQuicServer(config, shardCount, connectionIds);
	}

	private ShardedQuicServer (QuicServerConfig config, int shardCount, ConnectionIdHandler connectionIds) {
		checkCount(shardCount);
		if (config.certificateChainPem == null || config.privateKeyPem == null)
			throw new IllegalArgumentException("A server needs a certificate and its private key");
		this.connectionIds = connectionIds;
		certificateChainPem = config.certificateChainPem;
		privateKeyPem = config.privateKeyPem;
		idleTimeoutMillis = config.idleTimeoutMillis;
		webTransport = config.webTransport;
		applicationProtocols = webTransport ? new String[] {config.applicationProtocol, WebTransportHandler.PROTOCOL}
			: new String[] {config.applicationProtocol};
		try {
			setShardCount(shardCount);
			// Receives on a thread of the socket's own, which hands each datagram to its shard.
			socket = new UdpTransport(config.bindAddress == null ? new InetSocketAddress(config.port)
				: new InetSocketAddress(config.bindAddress, config.port), this::route);
		} catch (RuntimeException ex) {
			for (Shard shard : shards)
				shard.engine.dispose();
			throw ex;
		}
	}

	private static void checkCount (int shardCount) {
		if (shardCount < 1 || shardCount > MAX_SHARDS)
			throw new IllegalArgumentException("shardCount must be from 1 to " + MAX_SHARDS);
	}

	/**
	 * Changes how many shards take new connections. No connection is moved or closed by this.
	 * <ul>
	 * <li>More: new shards and threads are added, and new connections are spread over all of them. The connections there
	 * already stay where they are, so the load evens out only as clients come and go.</li>
	 * <li>Fewer: the highest-numbered shards stop taking new connections but keep the ones they have. Each such shard's
	 * thread ends once its last connection has. Raising the count again before then puts it back to work.</li>
	 * </ul>
	 * A client whose very first packets are in flight at the moment of the change may have to send them again, which QUIC
	 * does by itself.
	 * @param shardCount from 1 to {@link #MAX_SHARDS}
	 * @throws IllegalStateException if the server was disposed
	 */
	public void setShardCount (int shardCount) {
		checkCount(shardCount);
		synchronized (shardLock) {
			if (disposed) throw new IllegalStateException("The server was disposed");
			Shard[] current = shards;
			Shard[] changed = Arrays.copyOf(current, Math.max(current.length, shardCount));
			for (int i = 0; i < shardCount; i++) {
				if (changed[i] != null) continue;
				try {
					changed[i] = new Shard(i);
				} catch (RuntimeException ex) {
					for (int j = current.length; j < i; j++)
						changed[j].engine.dispose();
					throw ex;
				}
			}
			for (int i = current.length; i < changed.length; i++) {
				if (!started) break;
				changed[i].server.start();
				changed[i].thread.start();
			}
			shards = changed;
			activeCount = shardCount;
			// Those now retiring may have nothing left to wait for.
			for (int i = shardCount; i < changed.length; i++)
				LockSupport.unpark(changed[i].thread);
		}
	}

	/** Called by a retiring shard with nothing left to do. Says whether it may go; it may have been put back to work. */
	private boolean retire (Shard shard) {
		synchronized (shardLock) {
			Shard[] current = shards;
			// Shards go from the top down, so that the array has no gaps.
			if (shard.index < activeCount || shard.index != current.length - 1) return false;
			shards = Arrays.copyOf(current, current.length - 1);
			// The one below may have been waiting on this one.
			if (current.length >= 2) LockSupport.unpark(current[current.length - 2].thread);
			return true;
		}
	}

	/** Called on the socket's thread for each datagram that arrives. */
	private void route (SocketAddress from, ByteBuffer packet) {
		if (!started || stopping) return;
		int start = packet.position(), length = packet.remaining();
		if (length < 1) return;
		int offset, idLength;
		if ((packet.get(start) & 0x80) == 0) {
			// Short header: the Connection ID follows the first byte. It is one of this server's own.
			offset = start + 1;
			idLength = ConnectionIdHandler.LENGTH;
		} else {
			// Long header: a version, then the length of the Connection ID, then the ID.
			if (length < 6) return;
			offset = start + 6;
			idLength = packet.get(start + 5) & 0xFF;
		}
		if (idLength == 0 || length < offset - start + idLength) return;

		Shard[] current = shards;
		Shard shard = null;
		if (idLength == ConnectionIdHandler.LENGTH) {
			int index = connectionIds.shardOf(packet, offset);
			if (index >= 0 && index < current.length) shard = current[index];
		}
		if (shard == null) {
			// An ID the client made up, for a connection that is beginning. All its packets must reach the same shard, so the
			// choice is made from the ID alone.
			int hash = 0;
			for (int i = 0; i < idLength; i++)
				hash = 31 * hash + packet.get(offset + i);
			int active = Math.min(activeCount, current.length);
			if (active == 0) return;
			shard = current[(hash & 0x7FFFFFFF) % active];
		}
		byte[] data = new byte[length];
		packet.get(data);
		// When the shard cannot keep up the datagram is lost, which QUIC recovers from.
		if (shard.incoming.offer(new Datagram(from, data))) LockSupport.unpark(shard.thread);
	}

	/**
	 * Sets what happens to incoming connections. Until an acceptor is set, and whenever it is null, they are refused. The
	 * acceptor is called on the threads of the shards, possibly several at once.
	 */
	public void setAcceptor (ConnectionAcceptor acceptor) {
		this.acceptor = acceptor;
	}

	/**
	 * Starts the shards' threads, which begin accepting clients.
	 * @throws IllegalStateException if the server was already started, or was disposed
	 */
	public void start () {
		synchronized (shardLock) {
			if (disposed) throw new IllegalStateException("The server was disposed");
			if (started) throw new IllegalStateException("The server was already started");
			for (Shard shard : shards) {
				shard.server.start();
				shard.thread.start();
			}
			started = true;
		}
	}

	/**
	 * Runs a task on the thread of the shard a connection belongs to, soon. This is how to use a connection from anywhere
	 * but its own callbacks. Tasks for one connection run in the order they were given.
	 * @return false if the connection has ended or is not one of this server's, in which case the task is not run
	 */
	public boolean execute (QuicConnection connection, Runnable task) {
		Shard shard = owners.get(connection);
		if (shard == null || stopping) return false;
		shard.tasks.add(task);
		LockSupport.unpark(shard.thread);
		return true;
	}

	/** The UDP port the server is listening on. */
	public int port () {
		return socket.localAddress().getPort();
	}

	/** How many shards take new connections. */
	public int shardCount () {
		return activeCount;
	}

	/** How many shards there are, counting those that are retiring but still have connections. */
	public int liveShardCount () {
		return shards.length;
	}

	/** How many clients are connected */
	public int connectionCount () {
		int count = 0;
		for (Shard shard : shards)
			count += shard.connectionCount;
		return count;
	}

	/**
	 * Closes every connection, telling the clients and the listeners, stops the threads and frees the socket and native
	 * memory. Returns once the threads have stopped. Must not be called from a listener or a task.
	 */
	@Override
	public void dispose () {
		Shard[] all;
		boolean wasStarted;
		synchronized (shardLock) {
			if (disposed) return;
			all = shards;
			for (Shard shard : all) {
				if (shard.thread == Thread.currentThread())
					throw new IllegalStateException("The server cannot be disposed from one of its own threads");
			}
			disposed = true;
			stopping = true;
			wasStarted = started;
		}
		boolean interrupted = false;
		for (Shard shard : all) {
			if (wasStarted) {
				LockSupport.unpark(shard.thread);
				while (true) {
					try {
						shard.thread.join();
						break;
					} catch (InterruptedException ex) {
						interrupted = true;
					}
				}
			} else {
				shard.engine.dispose();
			}
		}
		owners.clear();
		socket.dispose();
		if (interrupted) Thread.currentThread().interrupt();
	}

	private static final class Datagram {
		final SocketAddress from;
		final byte[] data;

		Datagram (SocketAddress from, byte[] data) {
			this.from = from;
			this.data = data;
		}
	}

	/** One of the servers this is made of, with the thread that runs it. Its transport is this object. */
	private final class Shard implements DatagramTransport, Runnable {
		final int index;
		final QuicEngine engine;
		final NativeQuicServer server;
		final Thread thread;
		final ArrayBlockingQueue<Datagram> incoming = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
		final ConcurrentLinkedQueue<Runnable> tasks = new ConcurrentLinkedQueue<>();
		volatile int connectionCount;

		Shard (int index) {
			this.index = index;
			QuicEngineConfig engineConfig = new QuicEngineConfig();
			engineConfig.certificateChainPem = certificateChainPem;
			engineConfig.privateKeyPem = privateKeyPem;
			engineConfig.idleTimeoutMillis = idleTimeoutMillis;
			engineConfig.applicationProtocols = applicationProtocols;
			// What lets a packet be routed: every Connection ID this shard gives out says which shard it is.
			engineConfig.connectionIdGenerator = id -> connectionIds.create(index, id);
			engine = new NativeQuicEngine(engineConfig);
			server = new NativeQuicServer(engine, this, false, webTransport);
			server.setAcceptor(this::accept);
			server.whenRemoved = owners::remove;
			thread = new Thread(this, "QuicGdx-Shard-" + index);
		}

		private ConnectionListener accept (QuicConnection connection) {
			ConnectionAcceptor current = acceptor;
			if (current == null) return null;
			// Before the acceptor is asked, so that it can already give the connection tasks.
			owners.put(connection, this);
			ConnectionListener listener = null;
			try {
				listener = current.accept(connection);
			} finally {
				if (listener == null) owners.remove(connection);
			}
			return listener;
		}

		@Override
		public void run () {
			try {
				while (!stopping) {
					try {
						for (Runnable task; (task = tasks.poll()) != null;)
							task.run();
						server.update();
					} catch (RuntimeException ex) {
						// What a listener or task threw must not end the shard and everyone on it.
						thread.getUncaughtExceptionHandler().uncaughtException(thread, ex);
					}
					connectionCount = server.connectionCount();
					if (!incoming.isEmpty() || !tasks.isEmpty()) continue;
					// A retiring shard is done when even connections that never got as far as the acceptor are gone.
					if (index >= activeCount && engine.connectionCount() == 0 && retire(this)) break;
					long sleep = Math.min(MAX_SLEEP_NANOS, server.nextUpdateNanos() - System.nanoTime());
					// A datagram or task that arrives from here on wakes the thread, or keeps it from sleeping at all.
					if (sleep > 0) LockSupport.parkNanos(this, sleep);
				}
			} finally {
				try {
					server.dispose();
				} finally {
					connectionCount = 0;
					engine.dispose();
				}
			}
		}

		// --- The shard's server sees the shared socket through these ---

		@Override
		public void send (SocketAddress to, ByteBuffer packet) {
			socket.send(to, packet);
		}

		@Override
		public SocketAddress receive (ByteBuffer packet) {
			Datagram datagram = incoming.poll();
			if (datagram == null) return null;
			packet.put(datagram.data);
			return datagram.from;
		}

		@Override
		public void dispose () {
		}
	}
}

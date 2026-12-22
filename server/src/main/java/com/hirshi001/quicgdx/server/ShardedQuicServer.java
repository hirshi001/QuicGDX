package com.hirshi001.quicgdx.server;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.LockSupport;

import com.badlogic.gdx.utils.Disposable;
import com.hirshi001.quicgdx.ConnectionAcceptor;
import com.hirshi001.quicgdx.ConnectionListener;
import com.hirshi001.quicgdx.QuicConnection;
import com.hirshi001.quicgdx.engine.NativeQuicEngine;
import com.hirshi001.quicgdx.engine.QuicEngine;
import com.hirshi001.quicgdx.engine.QuicEngineConfig;
import com.hirshi001.quicgdx.transport.DatagramBatch;
import com.hirshi001.quicgdx.transport.DatagramTransport;
import com.hirshi001.quicgdx.transport.UdpTransport;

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
	/** The longest a shard sleeps when it has nothing to do, in case something it was not told of needs doing. */
	private static final long MAX_SLEEP_NANOS = 10_000_000;

	/** Bound when the server is started. Read by the shards' threads and the socket's own. */
	private volatile UdpTransport socket;
	/** Made when the server is started. */
	private Thread socketThread;
	private final ConnectionIdHandler connectionIds;
	private final ConcurrentHashMap<QuicConnection, Shard> owners = new ConcurrentHashMap<>();

	// What a shard's engine is made from.
	/** A copy of what the server was made with, which shards added later are made with too. */
	private final ShardedQuicServerConfig config;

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
	 * Makes a server of {@code shardCount} shards. It takes up nothing, not even its port, until it is
	 * {@linkplain #start() started}.
	 * @param shardCount how many threads to spread connections over, from 1 to {@link #MAX_SHARDS}. The number of
	 *           processors is a reasonable most.
	 * @param config a {@link ShardedQuicServerConfig} to say everything; a plain {@link QuicServerConfig} leaves what only
	 *           a sharded server has as it is by default
	 * @throws IllegalArgumentException if the configuration has no certificate or private key, or a value out of range
	 */
	public static ShardedQuicServer create (QuicServerConfig config, int shardCount) {
		return new ShardedQuicServer(config, shardCount, new DefaultConnectionIdHandler());
	}

	/** As {@link #create(QuicServerConfig, int)}, with a say in how Connection IDs name their shards. */
	public static ShardedQuicServer create (QuicServerConfig config, int shardCount, ConnectionIdHandler connectionIds) {
		if (connectionIds == null) throw new IllegalArgumentException("connectionIds is null");
		return new ShardedQuicServer(config, shardCount, connectionIds);
	}

	private ShardedQuicServer (QuicServerConfig given, int shardCount, ConnectionIdHandler connectionIds) {
		checkCount(shardCount);
		// A copy, so that what the caller does with theirs afterwards changes nothing here.
		ShardedQuicServerConfig config = new ShardedQuicServerConfig(given);
		if (config.certificateChainPem == null || config.privateKeyPem == null)
			throw new IllegalArgumentException("A server needs a certificate and its private key");
		if (config.maxPacketSize < 1200 || config.maxPacketSize > 65527)
			throw new IllegalArgumentException("maxPacketSize must be from 1200 to 65527: " + config.maxPacketSize);
		if (config.receiveBatchSize < 1 || config.receiveBatchSize > 1024)
			throw new IllegalArgumentException("receiveBatchSize must be from 1 to 1024: " + config.receiveBatchSize);
		if (config.datagramPoolSize < 1 || config.datagramPoolSize > 1 << 20)
			throw new IllegalArgumentException("datagramPoolSize must be from 1 to 1048576: " + config.datagramPoolSize);
		if (config.shardQueueSize < 1 || config.shardQueueSize > 1 << 20)
			throw new IllegalArgumentException("shardQueueSize must be from 1 to 1048576: " + config.shardQueueSize);

		this.connectionIds = connectionIds;
		this.config = config;

		// The socket, the shards and the threads are all made by start().
		activeCount = shardCount;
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
			if (started)
				makeShards(shardCount);
			else
				activeCount = shardCount;
		}
	}

	/** Makes and starts the shards that are missing of the first {@code shardCount}, which become the active ones. */
	private void makeShards (int shardCount) {
		synchronized (shardLock) {
			Shard[] current = shards;
			Shard[] changed = Arrays.copyOf(current, Math.max(current.length, shardCount));
			for (int i = 0; i < shardCount; i++) {
				if (changed[i] != null) continue;
				try {
					changed[i] = new Shard(i);
				} catch (RuntimeException ex) {
					for (int j = current.length; j < i; j++)
						changed[j].server.dispose();
					throw ex;
				}
			}
			for (int i = current.length; i < changed.length; i++)
				changed[i].begin();
			shards = changed;
			activeCount = shardCount;
			// Those now retiring may have nothing left to wait for.
			for (int i = shardCount; i < changed.length; i++)
				changed[i].wakeup();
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
			if (current.length >= 2) current[current.length - 2].wakeup();
			return true;
		}
	}

	/** The body of the socket's thread: sleeps until the socket is readable, then empties it into the shards. */
	private void receiveUntilDisposed () {
		// One byte more than a packet may be, so that one too long shows itself by filling the buffer.
		int maxPacketSize = config.maxPacketSize;
		DatagramBatch batch = new DatagramBatch(config.receiveBatchSize, maxPacketSize + 1);
		// The shards given datagrams from the batch in hand, which are woken when it is done. No more than its size.
		Shard[] toWake = new Shard[config.receiveBatchSize];
		int toWakeCount = 0;
		// A datagram's holder that was filled and then turned away by its shard, kept for the next.
		Datagram unused = null;
		UdpTransport bound = socket;

		try {
			while (true) {
				bound.await(Long.MAX_VALUE);

				while (bound.receive(batch) > 0) {
					for (int i = 0; i < batch.count; i++) {

						try {
							ByteBuffer packet = batch.packets[i];
							if (packet.remaining() > maxPacketSize) continue;

							Shard shard = route(packet);
							if (shard == null) continue;

							// One the shard has finished with, if it has any, or else one that could not be handed over.
							Datagram datagram = shard.spare.poll();
							if (datagram == null) {
								datagram = unused != null ? unused : new Datagram(maxPacketSize);
								unused = null;
							}
							datagram.from = batch.addresses[i];
							datagram.length = packet.remaining();
							packet.get(datagram.data, 0, datagram.length);

							if (!shard.incoming.offer(datagram)) {
								// When the shard cannot keep up the datagram is lost, which QUIC recovers from.
								unused = datagram;
							} else if (!shard.wakePending) {
								shard.wakePending = true;
								toWake[toWakeCount++] = shard;
							}
						} catch (RuntimeException ex) {
							// One datagram that could not be handled must not end delivery of the rest.
							Thread thread = Thread.currentThread();
							thread.getUncaughtExceptionHandler().uncaughtException(thread, ex);
						}
					}
					for (int i = 0; i < toWakeCount; i++) {
						toWake[i].wakePending = false;
						toWake[i].wakeup();
						toWake[i] = null;
					}
					toWakeCount = 0;
				}
			}
		} catch (RuntimeException disposedOrBroken) {
			// dispose() closes the socket to stop this thread; a socket that fails ends it the same way.
		}
	}

	/**
	 * Says which shard a datagram is for, from its Connection ID alone, or null if it is for none: one cut short, or one
	 * that came before the server was started or after it began to stop. On the socket's thread. The buffer is left as it was.
	 */
	private Shard route (ByteBuffer packet) {
		if (!started || stopping) return null;

		int start = packet.position(), length = packet.remaining();
		if (length < 1) return null;

		int offset, idLength;
		if ((packet.get(start) & 0x80) == 0) {
			// Short header: the Connection ID follows the first byte. It is one of this server's own.
			offset = start + 1;
			idLength = ConnectionIdHandler.LENGTH;
		} else {
			// Long header: a version, then the length of the Connection ID, then the ID.
			if (length < 6) return null;
			offset = start + 6;
			idLength = packet.get(start + 5) & 0xFF;
		}
		if (idLength == 0 || length < offset - start + idLength) return null;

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
			if (active == 0) return null;
			shard = current[(hash & 0x7FFFFFFF) % active];
		}
		return shard;
	}

	/**
	 * Sets what happens to incoming connections. Until an acceptor is set, and whenever it is null, they are refused. The
	 * acceptor is called on the threads of the shards, possibly several at once.
	 */
	public void setAcceptor (ConnectionAcceptor acceptor) {
		this.acceptor = acceptor;
	}

	/**
	 * Binds the UDP socket, makes the shards and starts their threads and the socket's, which begin accepting clients.
	 * If any of that fails the server is left as it was, not started.
	 * @throws RuntimeException if the socket cannot be bound, such as when the port is in use, or a shard cannot be made,
	 *            such as when the certificate is not a valid one
	 * @throws IllegalStateException if the server was already started, or was disposed
	 */
	public void start () {
		synchronized (shardLock) {
			if (disposed) throw new IllegalStateException("The server was disposed");
			if (started) throw new IllegalStateException("The server was already started");
			UdpTransport bound = new UdpTransport(config.bindAddress == null ? new InetSocketAddress(config.port)
				: new InetSocketAddress(config.bindAddress, config.port));
			socket = bound;
			try {
				makeShards(activeCount);
			} catch (RuntimeException ex) {
				socket = null;
				bound.dispose();
				throw ex;
			}
			started = true;
			// A thread of the socket's own sleeps until datagrams arrive, and hands each to its shard.
			socketThread = new Thread(this::receiveUntilDisposed, "QuicGdx-Socket-" + socket.localAddress().getPort());
			socketThread.setDaemon(true);
			socketThread.start();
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
		return shard.server.execute(task);
	}

	/**
	 * The UDP port the server is listening on. Before it is started that is the port it was asked to use, which is 0 if
	 * it was left to the system to pick one.
	 */
	public int port () {
		UdpTransport bound = socket;
		return bound == null ? config.port : bound.localAddress().getPort();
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
			count += shard.server.connectionCount();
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
				if (shard.server.inLoop())
					throw new IllegalStateException("The server cannot be disposed from one of its own threads");
			}
			disposed = true;
			stopping = true;
			wasStarted = started;
		}
		boolean interrupted = false;
		// All told to stop before any is waited for, so that they finish together.
		for (Shard shard : all)
			shard.server.stopSoon();
		for (Shard shard : all)
			shard.server.dispose();
		owners.clear();
		UdpTransport bound = socket;
		if (bound != null) bound.dispose();
		while (socketThread != null && socketThread != Thread.currentThread()) {
			try {
				socketThread.join();
				break;
			} catch (InterruptedException ex) {
				interrupted = true;
			}
		}
		if (interrupted) Thread.currentThread().interrupt();
	}

	/** A datagram on its way from the socket's thread to a shard's. Used again and again, to save making one each time. */
	private static final class Datagram {
		SocketAddress from;
		/** As long as any datagram may be. */
		final byte[] data;
		int length;

		Datagram (int maxLength) {
			data = new byte[maxLength];
		}
	}

	/**
	 * A queue that one thread adds to and one other takes from, without locks and without making anything. It holds a
	 * fixed number of items, and turns away what does not fit.
	 */
	private static final class Ring<T> {
		private final Object[] items;
		private final int mask;
		/** Where the next item is taken from and where the next is put. Each is written by one thread only. */
		private volatile long head, tail;

		/** @param capacity at least 1; rounded up to a power of two */
		Ring (int capacity) {
			capacity = capacity <= 1 ? 1 : Integer.highestOneBit(capacity - 1) << 1;
			items = new Object[capacity];
			mask = capacity - 1;
		}

		/** On the adding thread. */
		boolean offer (T item) {
			long at = tail;
			if (at - head == items.length) return false;
			items[(int)at & mask] = item;
			// Written after the item, so that the other thread never finds a place that is still empty.
			tail = at + 1;
			return true;
		}

		/** On the taking thread. */
		@SuppressWarnings("unchecked")
		T poll () {
			long at = head;
			if (at == tail) return null;
			T item = (T)items[(int)at & mask];
			items[(int)at & mask] = null;
			head = at + 1;
			return item;
		}
	}

	/** One of the servers this is made of, which runs on a thread of its own. Its transport is this object. */
	private final class Shard implements DatagramTransport {
		final int index;
		final QuicEngine engine;
		final EventLoopQuicServer server;
		final ArrayBlockingQueue<Datagram> incoming = new ArrayBlockingQueue<>(config.shardQueueSize);
		/** Holders the shard has emptied, for the socket's thread to fill again. */
		final Ring<Datagram> spare = new Ring<>(Math.min(config.datagramPoolSize, config.shardQueueSize));
		/** Whether the socket's thread has yet to wake this shard for what it has queued. Only that thread's. */
		boolean wakePending;

		Shard (int index) {
			this.index = index;
			QuicEngineConfig engineConfig = NativeQuicServer.engineConfig(config);
			// What lets a packet be routed: every Connection ID this shard gives out says which shard it is.
			engineConfig.connectionIdGenerator = id -> connectionIds.create(index, id);
			engine = new NativeQuicEngine(engineConfig);
			// The server owns the engine, and frees it on the shard's thread when it is disposed.
			NativeQuicServer inner = new NativeQuicServer(engine, this, true, config.webTransport);
			inner.whenRemoved = owners::remove;
			server = new EventLoopQuicServer(inner, "QuicGdx-Shard-" + index);
			server.setAcceptor(this::accept);
			server.afterUpdate = this::afterUpdate;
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

		/** On the shard's thread, after each update. */
		private void afterUpdate () {
			// A retiring shard is done when even connections that never got as far as the acceptor are gone.
			if (index >= activeCount && incoming.isEmpty() && engine.connectionCount() == 0 && retire(this)) server.dispose();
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
			packet.put(datagram.data, 0, datagram.length);
			SocketAddress from = datagram.from;
			datagram.from = null;
			// Back to the socket's thread to be filled again. Beyond what is kept, it is left to be collected.
			spare.offer(datagram);
			return from;
		}

		/** A shard's datagrams come from the socket's thread, which {@linkplain #wakeup() says} when one has. */
		@Override
		public void await (long timeoutNanos) {
			// A wakeup can be used up by a lock taken since, so the queue is looked at, and no sleep is long.
			if (timeoutNanos > 0 && incoming.isEmpty()) LockSupport.parkNanos(this, Math.min(MAX_SLEEP_NANOS, timeoutNanos));
		}

		@Override
		public void wakeup () {
			LockSupport.unpark(server.thread());
		}

		void begin () {
			server.start();
		}

		@Override
		public void dispose () {
		}
	}
}

package com.hirshi001.quicgdx.engine;

import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;

import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

import com.badlogic.gdx.utils.GdxRuntimeException;
import com.hirshi001.quicgdx.ngtcp2.NativeConnection;
import com.hirshi001.quicgdx.ngtcp2.NativeTls;
import com.hirshi001.quicgdx.ngtcp2.Ngtcp2;
import com.hirshi001.quicgdx.ngtcp2.VersionCid;
import com.hirshi001.quicgdx.transport.DatagramTransport;

/**
 * The {@link QuicEngine} built on the native ngtcp2 and OpenSSL libraries. It speaks raw QUIC; WebTransport is not handled
 * yet.
 * <p>
 * Each connection stays with the peer address it started on. Packets for it from any other address are ignored, so a peer
 * whose address changes loses the connection to the idle timeout.
 * <p>
 * {@link #dispose()} frees every connection at once, without telling peers or calling listeners. To end connections
 * properly, close them and advance the engine first.
 */
public final class NativeQuicEngine implements QuicEngine {
	/**
	 * The length of every Connection ID issued by this library. Packets on an established connection do not say how long
	 * theirs is, so it has to be known in advance. Must match the native code.
	 */
	private static final int CONNECTION_ID_LENGTH = 16;
	/** Comfortably above the largest packet QUIC produces, which is bounded by what paths carry. */
	private static final int SEND_BUFFER_SIZE = 2048;
	/** The largest possible UDP datagram. */
	private static final int RECEIVE_BUFFER_SIZE = 65536;
	/** Native times must be above zero, so the first time the engine is given becomes this. */
	private static final long TIME_ORIGIN = 1_000_000_000L;
	/** Bounds one connection's share of an advance, so that a flood on one cannot starve the rest. */
	private static final int MAX_PACKETS_PER_ADVANCE = 512;

	private final long idleTimeoutNanos, handshakeTimeoutNanos, maxConnectionData, maxStreamData, maxStreams;
	private final int maxPacketSize;
	private final byte[][] trustedCertificates;

	private long context;
	private long serverTls;
	private long clientTls;
	private boolean trustLoaded;
	private boolean disposed;

	EngineAcceptor acceptor;
	private final HashMap<ConnectionId, NativeEngineConnection> routes = new HashMap<>();
	private final ArrayList<NativeEngineConnection> connections = new ArrayList<>();
	final ConnectionIdGenerator connectionIdGenerator;
	private final ArrayList<NativeEngineConnection> advancing = new ArrayList<>();
	/** The connections the next advance must visit, each once. */
	private final ArrayList<NativeEngineConnection> waiting = new ArrayList<>();
	private final ArrayList<NativeEngineConnection> heldBack = new ArrayList<>();
	/** Above zero while {@code receive} or {@code advance} is running. */
	private int busy;
	private Runnable wakeListener;
	private NativeEngineConnection[] timers = new NativeEngineConnection[16];
	private int timerCount;

	private final ByteBuffer sendBuffer = ByteBuffer.allocateDirect(SEND_BUFFER_SIZE);
	private final ByteBuffer receiveBuffer = ByteBuffer.allocateDirect(RECEIVE_BUFFER_SIZE);
	private final VersionCid header = new VersionCid();
	private final ConnectionId lookup = new ConnectionId();

	/** Packets produced while receiving, when there is no transport to send them through. Sent by the next advance. */
	private final ArrayDeque<SocketAddress> queuedAddresses = new ArrayDeque<>();
	private final ArrayDeque<byte[]> queuedPackets = new ArrayDeque<>();

	private boolean timeStarted;
	private long timeBase;
	private long lastTime;
	/** Above zero while native connection code, and so possibly a listener, is running. */
	private int nativeDepth;
	private Throwable listenerFailure;

	public NativeQuicEngine (QuicEngineConfig config) {
		idleTimeoutNanos = config.idleTimeoutMillis * 1_000_000L;
		handshakeTimeoutNanos = config.handshakeTimeoutMillis * 1_000_000L;
		maxConnectionData = config.maxConnectionData;
		if (config.maxPacketSize < 1200 || config.maxPacketSize > 65527)
			throw new IllegalArgumentException("maxPacketSize must be from 1200 to 65527: " + config.maxPacketSize);
		maxPacketSize = config.maxPacketSize;
		maxStreamData = config.maxStreamData;
		maxStreams = config.maxStreams;
		trustedCertificates = config.trustedCertificates;
		connectionIdGenerator = config.connectionIdGenerator;

		if ((config.certificateChainPem == null) != (config.privateKeyPem == null))
			throw new IllegalArgumentException("A certificate and its private key must be given together");
		byte[] alpn = null;
		if (config.certificateChainPem != null) alpn = encodeApplicationProtocols(config.applicationProtocols);

		context = NativeConnection.newContext();
		if (context == 0) throw new GdxRuntimeException("Could not create the native engine");
		if (config.certificateChainPem != null) {
			serverTls = NativeTls.newServer(config.certificateChainPem, config.privateKeyPem, alpn, alpn.length);
			if (serverTls == 0) {
				dispose();
				throw new IllegalArgumentException("The certificate or private key is not usable");
			}
		}
	}

	private static byte[] encodeApplicationProtocols (String[] protocols) {
		if (protocols == null || protocols.length == 0)
			throw new IllegalArgumentException("At least one application protocol is needed to accept connections");
		ByteBuffer encoded = ByteBuffer.allocate(256 * protocols.length);
		for (String protocol : protocols) {
			byte[] name = protocol.getBytes(StandardCharsets.UTF_8);
			if (name.length == 0 || name.length > 255)
				throw new IllegalArgumentException("An application protocol must be 1 to 255 bytes: " + protocol);
			encoded.put((byte)name.length).put(name);
		}
		byte[] result = new byte[encoded.position()];
		encoded.flip();
		encoded.get(result);
		return result;
	}

	// --- Time ---

	/** Converts a caller's time to the native one, which starts just above zero and never goes backwards. */
	private long toNativeTime (long nowNanos) {
		if (!timeStarted) {
			timeStarted = true;
			timeBase = nowNanos;
		}
		long time = Math.max(nowNanos - timeBase + TIME_ORIGIN, lastTime);
		lastTime = time;
		return time;
	}

	// --- Routing ---

	/** For tests: how many Connection IDs lead to a connection. */
	int routeCount () {
		return routes.size();
	}

	/**
	 * For tests: has a client's connection switch to another of the server's Connection IDs, as a client may at any time.
	 * @return whether it did; not if the server has issued no spare ID yet
	 */
	boolean rotateConnectionId (NativeEngineConnection connection) {
		if (connection.handle == 0 || NativeConnection.rotateConnectionId(connection.handle, lastTime) != 0) return false;
		connection.touch();
		return true;
	}

	/** For tests: {@link #rotateConnectionId} for every connection, giving how many did. */
	int rotateConnectionIds () {
		int count = 0;
		for (int i = 0, n = connections.size(); i < n; i++)
			if (rotateConnectionId(connections.get(i))) count++;
		return count;
	}

	void route (ConnectionId connectionId, NativeEngineConnection connection) {
		routes.put(connectionId, connection);
		connection.connectionIds.add(connectionId);
	}

	void unroute (ConnectionId connectionId, NativeEngineConnection connection) {
		if (routes.get(connectionId) == connection) routes.remove(connectionId);
		connection.connectionIds.remove(connectionId);
	}

	// --- Listener failures ---

	/**
	 * Records an exception thrown by application code that was called from native code, where it cannot be allowed to
	 * propagate. The call into the engine that led to it rethrows it once the engine's own work is done.
	 */
	void listenerFailed (Throwable failure) {
		if (listenerFailure == null) listenerFailure = failure;
	}

	private void rethrowListenerFailure () {
		Throwable failure = listenerFailure;
		if (failure == null) return;
		listenerFailure = null;
		if (failure instanceof RuntimeException) throw (RuntimeException)failure;
		if (failure instanceof Error) throw (Error)failure;
		throw new GdxRuntimeException(failure);
	}

	private void checkUsable () {
		if (disposed) throw new IllegalStateException("The engine has been disposed");
		if (nativeDepth > 0) throw new IllegalStateException("The engine cannot be driven from inside one of its listeners");
	}

	// --- QuicEngine ---

	@Override
	public void setAcceptor (EngineAcceptor acceptor) {
		this.acceptor = acceptor;
	}

	@Override
	public EngineConnection connect (SocketAddress peer, EngineConnectOptions options, EngineConnectionListener listener, long nowNanos) {
		checkUsable();
		if (peer == null) throw new IllegalArgumentException("peer must not be null");
		if (options.host == null || options.host.isEmpty()) throw new IllegalArgumentException("options.host must be set");
		byte[] pins = null;
		if (options.serverCertificateHashes != null) {
			pins = new byte[options.serverCertificateHashes.length * 32];
			for (int i = 0; i < options.serverCertificateHashes.length; i++) {
				byte[] hash = options.serverCertificateHashes[i];
				if (hash == null || hash.length != 32)
					throw new IllegalArgumentException("Each certificate hash must be a 32 byte SHA-256");
				System.arraycopy(hash, 0, pins, i * 32, 32);
			}
		}
		if (clientTls == 0) {
			clientTls = NativeTls.newClient();
			if (clientTls == 0) throw new GdxRuntimeException("Could not create the TLS client context");
		}
		if (pins == null || pins.length == 0) loadTrust();

		long now = toNativeTime(nowNanos);
		NativeEngineConnection connection = new NativeEngineConnection(this, peer, false, listener);
		long handle = NativeConnection.newClient(context, clientTls, connection, options.host, options.applicationProtocol,
			idleTimeoutNanos, handshakeTimeoutNanos, maxConnectionData, maxStreamData, maxStreams, maxStreams, maxPacketSize, now);
		if (handle <= 0 && handle > Integer.MIN_VALUE)
			throw new IllegalArgumentException("Could not create the connection: " + Ngtcp2.strerror((int)handle));
		connection.handle = handle;
		if (pins != null && pins.length > 0) NativeConnection.pinCertificates(handle, pins, pins.length / 32);
		register(connection);
		return connection;
	}

	/** Gives the client TLS context its certificate authorities, the first time a connection needs them. */
	private void loadTrust () {
		if (trustLoaded) return;
		trustLoaded = true;
		if (trustedCertificates != null) {
			for (byte[] der : trustedCertificates)
				if (!NativeTls.addTrusted(clientTls, der, der.length))
					throw new IllegalArgumentException("A trusted certificate is not valid DER");
			return;
		}
		// The bundled OpenSSL knows of no authorities on its own, so it is given the Java runtime's.
		try {
			TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
			factory.init((KeyStore)null);
			for (TrustManager manager : factory.getTrustManagers()) {
				if (!(manager instanceof X509TrustManager)) continue;
				for (X509Certificate authority : ((X509TrustManager)manager).getAcceptedIssuers()) {
					byte[] der = authority.getEncoded();
					NativeTls.addTrusted(clientTls, der, der.length);
				}
			}
		} catch (Exception ex) {
			throw new GdxRuntimeException("Could not load the Java runtime's trusted certificate authorities", ex);
		}
	}

	private void register (NativeEngineConnection connection) {
		byte[] initial = new byte[Ngtcp2.MAX_CIDLEN];
		int length = NativeConnection.initialConnectionId(connection.handle, initial);
		ConnectionId connectionId = new ConnectionId(java.util.Arrays.copyOf(initial, length));
		route(connectionId, connection);
		connection.listIndex = connections.size();
		connections.add(connection);
		// It has a first packet to send, or a first one to answer.
		needsAdvance(connection);
	}

	@Override
	public void setWakeListener (Runnable listener) {
		wakeListener = listener;
	}

	@Override
	public void receive (SocketAddress from, ByteBuffer packet, long nowNanos) {
		busy++;
		try {
			receiveNow(from, packet, nowNanos);
		} finally {
			busy--;
		}
	}

	private void receiveNow (SocketAddress from, ByteBuffer packet, long nowNanos) {
		checkUsable();
		long now = toNativeTime(nowNanos);
		int length = packet.remaining();
		// Longer than peers were told they may send: not one of theirs.
		if (length == 0 || length > maxPacketSize) return;

		// Native code reads from direct buffers only.
		ByteBuffer buffer;
		int offset;
		if (packet.isDirect()) {
			buffer = packet;
			offset = packet.position();
		} else {
			receiveBuffer.clear();
			receiveBuffer.put(packet.duplicate());
			buffer = receiveBuffer;
			offset = 0;
		}

		int rv = Ngtcp2.decodeVersionCid(header, buffer, offset, length, CONNECTION_ID_LENGTH);
		if (rv == Ngtcp2.ERR_VERSION_NEGOTIATION) {
			queueVersionNegotiation(from, buffer, offset);
			return;
		}
		if (rv != 0) return;

		lookup.set(buffer, offset + header.dcidOffset(), header.dcidLength());
		NativeEngineConnection connection = routes.get(lookup);
		if (connection == null) {
			// Only a long header packet with a real version can begin a connection.
			if (header.version() == 0 || serverTls == 0 || acceptor == null) return;
			connection = accept(from, buffer, offset, length, now);
			if (connection == null) return;
		} else if (!connection.peer.equals(from)) {
			return;
		}

		nativeDepth++;
		try {
			rv = NativeConnection.read(connection.handle, buffer, offset, length, now);
		} finally {
			nativeDepth--;
		}
		// What arrived may call for an answer, and has moved the connection's timers.
		needsAdvance(connection);
		if (rv == Ngtcp2.ERR_DRAINING) {
			closedByPeer(connection);
		} else if (rv == Ngtcp2.ERR_DROP_CONN) {
			finish(connection, failure(connection, rv));
		} else if (rv != 0) {
			queueErrorClose(connection, now);
			finish(connection, failure(connection, rv));
		}
		rethrowListenerFailure();
	}

	private NativeEngineConnection accept (SocketAddress from, ByteBuffer buffer, int offset, int length, long now) {
		NativeEngineConnection connection = new NativeEngineConnection(this, from, true, null);
		long handle = NativeConnection.newServer(context, serverTls, connection, buffer, offset, length, idleTimeoutNanos,
			handshakeTimeoutNanos, maxConnectionData, maxStreamData, maxStreams, maxStreams, maxPacketSize, now);
		if (handle <= 0 && handle > Integer.MIN_VALUE) return null;
		connection.handle = handle;
		register(connection);
		// Until the client learns the server's own Connection ID, it keeps using the one it made up.
		route(lookup.copy(), connection);
		return connection;
	}

	private void queueVersionNegotiation (SocketAddress to, ByteBuffer buffer, int offset) {
		byte[] theirSource = new byte[header.scidLength()];
		byte[] theirDestination = new byte[header.dcidLength()];
		for (int i = 0; i < theirSource.length; i++)
			theirSource[i] = buffer.get(offset + header.scidOffset() + i);
		for (int i = 0; i < theirDestination.length; i++)
			theirDestination[i] = buffer.get(offset + header.dcidOffset() + i);
		byte[] reply = new byte[256 + theirSource.length + theirDestination.length];
		int length = Ngtcp2.writeVersionNegotiation(reply, (int)System.nanoTime(), theirSource, theirDestination,
			new int[] {Ngtcp2.PROTO_VER_V1});
		if (length > 0) queue(to, java.util.Arrays.copyOf(reply, length));
	}

	private void queueErrorClose (NativeEngineConnection connection, long now) {
		int length = NativeConnection.writeErrorClose(connection.handle, sendBuffer, 0, SEND_BUFFER_SIZE, now);
		if (length <= 0) return;
		byte[] copy = new byte[length];
		sendBuffer.clear();
		sendBuffer.get(copy);
		queue(connection.peer, copy);
	}

	private void queue (SocketAddress to, byte[] packet) {
		queuedAddresses.add(to);
		queuedPackets.add(packet);
	}

	private void sendFromBuffer (DatagramTransport transport, SocketAddress to, int length) {
		sendBuffer.clear();
		sendBuffer.limit(length);
		transport.send(to, sendBuffer);
	}

	@Override
	public int connectionCount () {
		return connections.size();
	}

	@Override
	public long advance (long nowNanos, DatagramTransport transport) {
		busy++;
		try {
			return advanceNow(nowNanos, transport);
		} finally {
			busy--;
		}
	}

	private long advanceNow (long nowNanos, DatagramTransport transport) {
		checkUsable();
		long now = toNativeTime(nowNanos);

		while (!queuedPackets.isEmpty())
			transport.send(queuedAddresses.remove(), ByteBuffer.wrap(queuedPackets.remove()));

		// Connections whose schedulers kept something back are asked again each time, as what they were waiting for is
		// theirs to know.
		for (int i = 0, n = heldBack.size(); i < n; i++) {
			NativeEngineConnection held = heldBack.get(i);
			held.heldBack = false;
			needsAdvance(held);
		}
		heldBack.clear();

		// Only connections with something to do are visited: those whose timers have run out, and those that have
		// received a packet or been used by the application since they were last here.
		while (timerCount > 0 && timers[0].deadline <= now) {
			NativeEngineConnection due = timers[0];
			setDeadline(due, Long.MAX_VALUE);
			needsAdvance(due);
		}
		// Listeners called along the way can give connections more to do, and close them.
		advancing.clear();
		advancing.addAll(waiting);
		waiting.clear();
		int done = 0;
		try {
			for (; done < advancing.size(); done++) {
				NativeEngineConnection connection = advancing.get(done);
				connection.waiting = false;
				if (connection.handle == 0) continue;
				long expiry = advance(connection, now, transport);
				if (connection.handle == 0) continue;
				if (expiry <= now)
					needsAdvance(connection);
				else
					setDeadline(connection, expiry);
			}
		} finally {
			// If the transport failed, those not reached are still owed their turn.
			for (int i = done; i < advancing.size(); i++) {
				NativeEngineConnection connection = advancing.get(i);
				connection.waiting = false;
				needsAdvance(connection);
			}
			advancing.clear();
		}

		rethrowListenerFailure();
		// Anything waiting now was put there during this call, and is owed a prompt second one.
		if (!waiting.isEmpty()) return nowNanos;
		return timerCount == 0 ? Long.MAX_VALUE : timers[0].deadline - TIME_ORIGIN + timeBase;
	}

	/** Has the next call to advance visit a connection, without counting as a reason to call it sooner. */
	void heldBack (NativeEngineConnection connection) {
		if (connection.heldBack) return;
		connection.heldBack = true;
		heldBack.add(connection);
	}

	/** Has the next advance visit a connection. Called whenever one is given something that may need sending. */
	void needsAdvance (NativeEngineConnection connection) {
		if (connection.waiting || connection.handle == 0) return;
		connection.waiting = true;
		waiting.add(connection);
		// Inside receive and advance the caller is about to find out anyway.
		if (busy == 0 && wakeListener != null) wakeListener.run();
	}

	/**
	 * Sets the native time at which a connection is next visited even if nothing happens to it, or with
	 * {@link Long#MAX_VALUE} that it is not. The connections with such times are kept as a binary heap, soonest first.
	 */
	private void setDeadline (NativeEngineConnection connection, long deadline) {
		int index = connection.timerIndex;
		if (deadline == Long.MAX_VALUE) {
			if (index < 0) return;
			connection.timerIndex = -1;
			NativeEngineConnection last = timers[--timerCount];
			timers[timerCount] = null;
			if (last == connection) return;
			timers[index] = last;
			last.timerIndex = index;
			siftUp(last);
			siftDown(last);
			return;
		}
		connection.deadline = deadline;
		if (index < 0) {
			if (timerCount == timers.length) timers = java.util.Arrays.copyOf(timers, timerCount * 2);
			connection.timerIndex = timerCount;
			timers[timerCount++] = connection;
		}
		siftUp(connection);
		siftDown(connection);
	}

	private void siftUp (NativeEngineConnection connection) {
		int index = connection.timerIndex;
		while (index > 0) {
			int parent = (index - 1) >>> 1;
			NativeEngineConnection above = timers[parent];
			if (above.deadline <= connection.deadline) break;
			timers[index] = above;
			above.timerIndex = index;
			index = parent;
		}
		timers[index] = connection;
		connection.timerIndex = index;
	}

	private void siftDown (NativeEngineConnection connection) {
		int index = connection.timerIndex;
		while (true) {
			int child = 2 * index + 1;
			if (child >= timerCount) break;
			if (child + 1 < timerCount && timers[child + 1].deadline < timers[child].deadline) child++;
			NativeEngineConnection below = timers[child];
			if (below.deadline >= connection.deadline) break;
			timers[index] = below;
			below.timerIndex = index;
			index = child;
		}
		timers[index] = connection;
		connection.timerIndex = index;
	}

	/** Returns the native time at which the connection next needs attention, or {@link Long#MAX_VALUE}. */
	private long advance (NativeEngineConnection connection, long now, DatagramTransport transport) {
		long handle = connection.handle;
		if (connection.closeRequested) {
			int length = NativeConnection.writeApplicationClose(handle, sendBuffer, 0, SEND_BUFFER_SIZE,
				connection.closeErrorCode, connection.closeMessage, now);
			if (length > 0) sendFromBuffer(transport, connection.peer, length);
			finish(connection, new EngineCloseReason(EngineCloseReason.Kind.APPLICATION, false, connection.closeErrorCode,
				connection.closeMessage));
			return Long.MAX_VALUE;
		}

		// The expiry is an unsigned value, with the largest meaning never; as a signed one that is negative.
		long expiry = NativeConnection.expiry(handle);
		if (expiry >= 0 && expiry <= now) {
			int rv;
			nativeDepth++;
			try {
				rv = NativeConnection.handleExpiry(handle, now);
			} finally {
				nativeDepth--;
			}
			if (rv == Ngtcp2.ERR_IDLE_CLOSE || rv == Ngtcp2.ERR_HANDSHAKE_TIMEOUT) {
				EngineCloseReason.Kind kind = connection.handshakeCompleted() ? EngineCloseReason.Kind.TIMEOUT
					: EngineCloseReason.Kind.CONNECT_FAILED;
				finish(connection, new EngineCloseReason(kind, false, 0, connection.handshakeCompleted()
					? "Nothing was heard from the peer for too long" : "The peer did not answer in time"));
				return Long.MAX_VALUE;
			}
			if (rv != 0) {
				int length = NativeConnection.writeErrorClose(handle, sendBuffer, 0, SEND_BUFFER_SIZE, now);
				if (length > 0) sendFromBuffer(transport, connection.peer, length);
				finish(connection, failure(connection, rv));
				return Long.MAX_VALUE;
			}
		}

		connection.openPendingStreams();

		for (int i = 0; i < MAX_PACKETS_PER_ADVANCE; i++) {
			int length;
			connection.planPacket();
			// A scheduler is the application's code, and may have closed the connection.
			if (connection.closeRequested) return now;
			nativeDepth++;
			try {
				length = NativeConnection.write(handle, sendBuffer, 0, SEND_BUFFER_SIZE, now);
			} finally {
				nativeDepth--;
			}
			if (length == 0) break;
			if (length < 0) {
				int closeLength = NativeConnection.writeErrorClose(handle, sendBuffer, 0, SEND_BUFFER_SIZE, now);
				if (closeLength > 0) sendFromBuffer(transport, connection.peer, closeLength);
				finish(connection, failure(connection, length));
				return Long.MAX_VALUE;
			}
			sendFromBuffer(transport, connection.peer, length);
			// Stopped by the limit with more to send: come straight back.
			if (i == MAX_PACKETS_PER_ADVANCE - 1) return now;
		}

		expiry = NativeConnection.expiry(handle);
		return expiry < 0 ? Long.MAX_VALUE : expiry;
	}

	private EngineCloseReason failure (NativeEngineConnection connection, int error) {
		EngineCloseReason.Kind kind = connection.handshakeCompleted() ? EngineCloseReason.Kind.ERROR : EngineCloseReason.Kind.CONNECT_FAILED;
		return new EngineCloseReason(kind, false, -error, Ngtcp2.strerror(error));
	}

	private void closedByPeer (NativeEngineConnection connection) {
		long handle = connection.handle;
		long errorCode = NativeConnection.peerCloseErrorCode(handle);
		String message = NativeConnection.peerCloseReason(handle);
		EngineCloseReason.Kind kind;
		if (NativeConnection.isPeerCloseApplication(handle) && connection.handshakeCompleted()) {
			kind = EngineCloseReason.Kind.APPLICATION;
		} else {
			kind = connection.handshakeCompleted() ? EngineCloseReason.Kind.ERROR : EngineCloseReason.Kind.CONNECT_FAILED;
			if (message == null || message.isEmpty()) message = "The peer reported QUIC error 0x" + Long.toHexString(errorCode);
		}
		finish(connection, new EngineCloseReason(kind, true, errorCode, message));
	}

	/** Removes a connection, frees its native half, and tells its listener. Never called while native code is running. */
	private void finish (NativeEngineConnection connection, EngineCloseReason reason) {
		if (connection.handle == 0) return;
		release(connection);
		connection.closed(reason);
	}

	private void release (NativeEngineConnection connection) {
		for (ConnectionId connectionId : connection.connectionIds)
			if (routes.get(connectionId) == connection) routes.remove(connectionId);
		connection.connectionIds.clear();
		setDeadline(connection, Long.MAX_VALUE);
		// The last takes its place, which unlike closing the gap costs the same however many there are.
		NativeEngineConnection last = connections.remove(connections.size() - 1);
		if (last != connection) {
			connections.set(connection.listIndex, last);
			last.listIndex = connection.listIndex;
		}
		long handle = connection.handle;
		connection.handle = 0;
		NativeConnection.free(handle);
	}

	@Override
	public void dispose () {
		if (disposed) return;
		if (nativeDepth > 0) throw new IllegalStateException("The engine cannot be disposed from inside one of its listeners");
		disposed = true;
		for (NativeEngineConnection connection : new ArrayList<>(connections))
			release(connection);
		if (clientTls != 0) NativeTls.free(clientTls);
		if (serverTls != 0) NativeTls.free(serverTls);
		if (context != 0) NativeConnection.freeContext(context);
		clientTls = serverTls = context = 0;
	}
}

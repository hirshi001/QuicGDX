package com.hirshi001.quicgdx.engine;

import java.net.SocketAddress;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;

import com.badlogic.gdx.utils.LongMap;
import com.hirshi001.quicgdx.ngtcp2.ConnectionCallbacks;
import com.hirshi001.quicgdx.ngtcp2.NativeConnection;
import com.hirshi001.quicgdx.ngtcp2.Ngtcp2;

/**
 * A connection of a {@link NativeQuicEngine}: the application's view of it, and the receiver of what the native connection
 * reports.
 */
final class NativeEngineConnection implements EngineConnection, ConnectionCallbacks {
	private final NativeQuicEngine engine;
	final SocketAddress peer;
	final boolean server;
	/** The native connection, or 0 once the connection has closed and it has been freed. */
	long handle;
	EngineConnectionListener listener;
	private Object userObject;

	private boolean connected;
	private String applicationProtocol;
	/** The Connection IDs that route packets to this connection, all of which are removed when it closes. */
	final ArrayList<ConnectionId> connectionIds = new ArrayList<>();
	/** By ID. Keyed by the number itself, as looking one up happens for every packet and must not allocate. */
	private final LongMap<NativeEngineStream> streams = new LongMap<>();
	/** Streams the application has opened that the peer does not allow yet, oldest first. */
	private final ArrayDeque<NativeEngineStream> pendingStreams = new ArrayDeque<>();

	// The engine's bookkeeping: whether the next advance is to visit this connection, where it is among the engine's timers
	// (or -1) and when its own runs out, and where it is in the engine's list.
	boolean waiting;
	int timerIndex = -1;
	long deadline;
	int listIndex;

	private EngineSendScheduler scheduler;
	/** What the scheduler is shown. As many streams as this are listed for it at most. */
	private final long[] readyIds = new long[64];
	private final long[] readyUnsent = new long[64];
	private final long[] planIds = new long[NativeConnection.MAX_SEND_PLAN];
	private final int[] planLimits = new int[NativeConnection.MAX_SEND_PLAN];
	private final Budget budget = new Budget();
	private final ArrayList<EngineStream> ready = new ArrayList<>();

	/** Whether the scheduler kept something back, and the engine has this connection down to be asked again. */
	boolean heldBack;

	/** Set by {@link #close}; the engine carries it out the next time it advances. */
	boolean closeRequested;
	long closeErrorCode;
	String closeMessage;

	NativeEngineConnection (NativeQuicEngine engine, SocketAddress peer, boolean server, EngineConnectionListener listener) {
		this.engine = engine;
		this.peer = peer;
		this.server = server;
		this.listener = listener;
	}

	// --- EngineConnection ---

	@Override
	public String applicationProtocol () {
		return applicationProtocol;
	}

	@Override
	public boolean isConnected () {
		return connected && handle != 0 && !closeRequested;
	}

	boolean handshakeCompleted () {
		return connected;
	}

	@Override
	public EngineStream openStream (boolean bidirectional, EngineStreamListener listener) {
		if (handle == 0 || closeRequested) throw new IllegalStateException("The connection is closed");
		NativeEngineStream stream = new NativeEngineStream(this, NativeEngineStream.NOT_OPEN, bidirectional, true, listener);
		pendingStreams.add(stream);
		openPendingStreams();
		touch();
		return stream;
	}

	/** Opens as many waiting streams as the peer now allows, in the order they were asked for within each kind. */
	void openPendingStreams () {
		if (pendingStreams.isEmpty() || handle == 0) return;
		boolean bidirectionalBlocked = false, oneWayBlocked = false;
		for (Iterator<NativeEngineStream> it = pendingStreams.iterator(); it.hasNext();) {
			NativeEngineStream stream = it.next();
			if (stream.isBidirectional() ? bidirectionalBlocked : oneWayBlocked) continue;
			long id = NativeConnection.openStream(handle, stream.isBidirectional());
			if (id == Ngtcp2.ERR_STREAM_ID_BLOCKED) {
				if (stream.isBidirectional())
					bidirectionalBlocked = true;
				else
					oneWayBlocked = true;
				continue;
			}
			it.remove();
			if (id < 0) {
				// The stream can never be opened; there is nothing to tell the peer.
				stream.gone = true;
				continue;
			}
			streams.put(id, stream);
			stream.opened(id);
		}
	}

	void abandonPendingStream (NativeEngineStream stream) {
		pendingStreams.remove(stream);
		stream.gone = true;
	}

	@Override
	public boolean sendDatagram (byte[] data, int offset, int length) {
		if (offset < 0 || length < 0 || offset + length > data.length)
			throw new IndexOutOfBoundsException("offset " + offset + ", length " + length + ", array " + data.length);
		if (!isConnected()) return false;
		touch();
		return NativeConnection.sendDatagram(handle, data, offset, length);
	}

	@Override
	public int maxDatagramSize () {
		return isConnected() ? NativeConnection.maxDatagramSize(handle) : 0;
	}

	@Override
	public void close (long errorCode, String reason) {
		if (errorCode < 0) throw new IllegalArgumentException("errorCode must not be negative: " + errorCode);
		if (handle == 0 || closeRequested) return;
		// This may be running inside a listener, which is to say inside the native connection, so it cannot be torn down
		// here.
		closeRequested = true;
		closeErrorCode = errorCode;
		closeMessage = reason == null ? "" : reason;
		touch();
	}

	/** Called when the application has given the connection something to send. */
	void touch () {
		engine.needsAdvance(this);
	}

	@Override
	public void setSendScheduler (EngineSendScheduler scheduler) {
		this.scheduler = scheduler;
	}

	/**
	 * Asks the scheduler, if there is one and anything of the application's could be sent, what the next packet should
	 * hold, and tells the native connection.
	 */
	void planPacket () {
		if (scheduler == null) return;
		int result = NativeConnection.readyStreams(handle, readyIds, readyUnsent, readyIds.length);
		int count = result & NativeConnection.READY_COUNT_MASK;
		boolean datagramWaiting = (result & NativeConnection.READY_DATAGRAM) != 0;
		// Asked even with only one thing to send, as it may want that kept back.
		if (count == 0 && !datagramWaiting) return;
		ready.clear();
		for (int i = 0; i < count; i++) {
			NativeEngineStream stream = streams.get(readyIds[i]);
			if (stream == null) continue;
			stream.unsent = readyUnsent[i];
			ready.add(stream);
		}
		int planned = 0;
		// Close to what a packet carries of streams, once its own needs are met.
		int size = NativeConnection.maxDatagramSize(handle);
		budget.room = size > 0 ? size : 1100;
		budget.hold = false;
		try {
			// Once to begin with, whatever is waiting, and then for as long as there are streams left to name.
			while (planned < planIds.length && budget.room > 0 && (planned == 0 || !ready.isEmpty())) {
				budget.limit = 0;
				EngineStream chosen = scheduler.next(this, ready, datagramWaiting, budget);
				if (!(chosen instanceof NativeEngineStream) || chosen.connection() != this || chosen.id() < 0) break;
				NativeEngineStream stream = (NativeEngineStream)chosen;
				// Each stream is named once for a packet, or a limit would mean nothing.
				if (!ready.remove(stream)) break;
				planIds[planned] = stream.id();
				planLimits[planned] = budget.limit;
				planned++;
				if (budget.hold) break;
				long take = Math.min(stream.unsent, budget.room);
				if (budget.limit > 0) take = Math.min(take, budget.limit);
				// What it costs the packet to say which stream the bytes belong to, and where.
				budget.room -= take + 8;
			}
		} catch (Throwable ex) {
			engine.listenerFailed(ex);
			planned = 0;
			budget.hold = false;
		} finally {
			ready.clear();
		}
		if (planned > 0 || budget.hold) NativeConnection.setSendPlan(handle, planIds, planLimits, planned, budget.hold);
		// What was kept back is offered to the scheduler again the next time the engine advances.
		if (budget.hold) engine.heldBack(this);
	}

	private static final class Budget implements EngineSendBudget {
		long room;
		int limit;
		boolean hold;

		@Override
		public void hold () {
			hold = true;
		}

		@Override
		public int remaining () {
			return (int)Math.max(0, room);
		}

		@Override
		public void limit (int maxBytes) {
			if (maxBytes <= 0) throw new IllegalArgumentException("maxBytes must be above zero: " + maxBytes);
			limit = maxBytes;
		}
	}

	@Override
	public Object getUserObject () {
		return userObject;
	}

	@Override
	public void setUserObject (Object userObject) {
		this.userObject = userObject;
	}

	/** Called by the engine once the native connection is gone. */
	void closed (EngineCloseReason reason) {
		connected = false;
		for (NativeEngineStream stream : streams.values())
			stream.gone = true;
		for (NativeEngineStream stream : pendingStreams)
			stream.gone = true;
		streams.clear();
		pendingStreams.clear();
		if (listener != null) {
			try {
				listener.onClosed(this, reason);
			} catch (Throwable ex) {
				engine.listenerFailed(ex);
			}
		}
	}

	// --- ConnectionCallbacks: called from native code, so nothing here may throw ---

	@Override
	public void onHandshakeCompleted () {
		connected = true;
		applicationProtocol = NativeConnection.applicationProtocol(handle);
		try {
			if (server) {
				EngineAcceptor acceptor = engine.acceptor;
				listener = acceptor == null ? null : acceptor.accept(this);
				if (listener == null) close(0, "refused");
			} else if (listener != null) {
				listener.onConnected(this);
			}
			openPendingStreams();
		} catch (Throwable ex) {
			engine.listenerFailed(ex);
		}
	}

	@Override
	public void onStreamOpened (long streamId) {
		boolean bidirectional = (streamId & 2) == 0;
		NativeEngineStream stream = new NativeEngineStream(this, streamId, bidirectional, false, null);
		streams.put(streamId, stream);
		try {
			if (listener != null && !closeRequested) stream.listener = listener.onStreamOpened(this, stream);
		} catch (Throwable ex) {
			engine.listenerFailed(ex);
		}
		if (stream.listener == null) {
			// Refused: read nothing, and send nothing back.
			stream.stopReading(0);
			stream.reset(0);
		}
	}

	@Override
	public void onStreamData (long streamId, byte[] data, int length, boolean fin) {
		NativeEngineStream stream = streams.get(streamId);
		if (stream == null || stream.readStopped || stream.listener == null) return;
		try {
			if (length > 0) stream.listener.onData(stream, data, 0, length);
			// The listener may have been replaced, or reading stopped, while handling the data.
			if (fin && !stream.readStopped && stream.listener != null) stream.listener.onFinished(stream);
		} catch (Throwable ex) {
			engine.listenerFailed(ex);
		}
	}

	@Override
	public void onStreamReset (long streamId, long errorCode) {
		NativeEngineStream stream = streams.get(streamId);
		if (stream == null || stream.readStopped || stream.listener == null) return;
		try {
			stream.listener.onReset(stream, errorCode);
		} catch (Throwable ex) {
			engine.listenerFailed(ex);
		}
	}

	@Override
	public void onStreamStopSending (long streamId, long errorCode) {
		NativeEngineStream stream = streams.get(streamId);
		if (stream == null) return;
		stream.stoppedByPeer = true;
		if (stream.listener == null) return;
		try {
			stream.listener.onStopped(stream, errorCode);
		} catch (Throwable ex) {
			engine.listenerFailed(ex);
		}
	}

	@Override
	public void onStreamClosed (long streamId) {
		NativeEngineStream stream = streams.remove(streamId);
		if (stream != null) stream.gone = true;
	}

	@Override
	public void onDatagram (byte[] data, int length) {
		if (listener == null || closeRequested) return;
		try {
			listener.onDatagram(this, data, 0, length);
		} catch (Throwable ex) {
			engine.listenerFailed(ex);
		}
	}

	@Override
	public void onNewConnectionId (byte[] connectionId) {
		if (engine.connectionIdGenerator != null) engine.connectionIdGenerator.generate(connectionId);
	}

	@Override
	public void onConnectionIdIssued (byte[] connectionId) {
		engine.route(new ConnectionId(connectionId), this);
	}

	@Override
	public void onConnectionIdRetired (byte[] connectionId) {
		engine.unroute(new ConnectionId(connectionId), this);
	}
}

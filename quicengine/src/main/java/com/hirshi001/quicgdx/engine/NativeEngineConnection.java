package com.hirshi001.quicgdx.engine;

import java.net.SocketAddress;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;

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
	private final HashMap<Long, NativeEngineStream> streams = new HashMap<>();
	/** Streams the application has opened that the peer does not allow yet, oldest first. */
	private final ArrayDeque<NativeEngineStream> pendingStreams = new ArrayDeque<>();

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
	public void onConnectionIdIssued (byte[] connectionId) {
		engine.route(new ConnectionId(connectionId), this);
	}

	@Override
	public void onConnectionIdRetired (byte[] connectionId) {
		engine.unroute(new ConnectionId(connectionId), this);
	}
}

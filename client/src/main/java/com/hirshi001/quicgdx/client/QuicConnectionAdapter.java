package com.hirshi001.quicgdx.client;

import com.hirshi001.quicgdx.CloseReason;
import com.hirshi001.quicgdx.ConnectionListener;
import com.hirshi001.quicgdx.Protocol;
import com.hirshi001.quicgdx.QuicConnection;
import com.hirshi001.quicgdx.QuicStream;
import com.hirshi001.quicgdx.StreamListener;
import com.hirshi001.quicgdx.engine.EngineCloseReason;
import com.hirshi001.quicgdx.engine.EngineConnection;
import com.hirshi001.quicgdx.engine.EngineConnectionListener;
import com.hirshi001.quicgdx.engine.EngineStream;
import com.hirshi001.quicgdx.engine.EngineStreamListener;

/**
 * Presents a connection of the QUIC engine as a {@link QuicConnection}: give it to the engine as the connection's listener,
 * and it passes the connection's events on to a {@link ConnectionListener}.
 */
public final class QuicConnectionAdapter implements QuicConnection, EngineConnectionListener {
	private EngineConnection connection;
	private ConnectionListener listener;
	private Runnable whenClosed;
	private Object userObject;
	private boolean closed;

	/**
	 * @param connection the engine's connection, or null if it is only made after this, in which case {@link #attach} must be
	 *           called before the engine is next driven
	 * @param listener receives the connection's events; may be null, and may be set later
	 */
	public QuicConnectionAdapter (EngineConnection connection, ConnectionListener listener) {
		this.connection = connection;
		this.listener = listener;
	}

	public void attach (EngineConnection connection) {
		this.connection = connection;
	}

	public void setListener (ConnectionListener listener) {
		this.listener = listener;
	}

	/** Sets something to run once the connection has closed and its listener has been told. */
	public void whenClosed (Runnable whenClosed) {
		this.whenClosed = whenClosed;
	}

	/** Ends a connection that never came to exist, such as one to a host whose name could not be found. */
	public void fail (String message) {
		if (closed) return;
		closed = true;
		if (listener != null) listener.onClosed(this, new CloseReason(CloseReason.Kind.CONNECT_FAILED, false, 0, message));
		if (whenClosed != null) whenClosed.run();
	}

	/** The game-facing API has error codes of 31 bits, where QUIC allows 62. Larger ones become the largest it can show. */
	public static int toInt (long errorCode) {
		return errorCode < 0 || errorCode > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int)errorCode;
	}

	/** Converts the engine's account of why a connection ended to the game-facing API's. */
	public static CloseReason toCloseReason (EngineCloseReason reason) {
		return new CloseReason(CloseReason.Kind.valueOf(reason.kind.name()), reason.byPeer, toInt(reason.errorCode),
			reason.message);
	}

	// --- QuicConnection ---

	@Override
	public Protocol protocol () {
		return Protocol.QUIC;
	}

	@Override
	public boolean isConnected () {
		return connection != null && !closed && connection.isConnected();
	}

	@Override
	public QuicStream openStream (boolean bidirectional, StreamListener listener) {
		if (connection == null || closed) throw new IllegalStateException("The connection is closed");
		QuicStreamAdapter stream = new QuicStreamAdapter(this, null, listener);
		stream.stream = connection.openStream(bidirectional, stream);
		return stream;
	}

	@Override
	public boolean sendDatagram (byte[] data, int offset, int length) {
		return connection != null && !closed && connection.sendDatagram(data, offset, length);
	}

	@Override
	public int maxDatagramSize () {
		return connection == null || closed ? 0 : connection.maxDatagramSize();
	}

	@Override
	public void close (int errorCode, String reason) {
		if (errorCode < 0) throw new IllegalArgumentException("errorCode must not be negative: " + errorCode);
		if (connection != null && !closed) connection.close(errorCode, reason);
	}

	@Override
	public Object getUserObject () {
		return userObject;
	}

	@Override
	public void setUserObject (Object userObject) {
		this.userObject = userObject;
	}

	// --- EngineConnectionListener ---

	@Override
	public void onConnected (EngineConnection connection) {
		if (listener != null) listener.onConnected(this);
	}

	@Override
	public EngineStreamListener onStreamOpened (EngineConnection connection, EngineStream stream) {
		if (listener == null) return null;
		QuicStreamAdapter adapter = new QuicStreamAdapter(this, stream, null);
		adapter.listener = listener.onStreamOpened(this, adapter);
		return adapter.listener == null ? null : adapter;
	}

	@Override
	public void onDatagram (EngineConnection connection, byte[] data, int offset, int length) {
		if (listener != null) listener.onDatagram(this, data, offset, length);
	}

	@Override
	public void onClosed (EngineConnection connection, EngineCloseReason reason) {
		closed = true;
		try {
			if (listener != null) listener.onClosed(this, toCloseReason(reason));
		} finally {
			if (whenClosed != null) whenClosed.run();
		}
	}
}

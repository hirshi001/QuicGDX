package com.hirshi001.quicgdx.client;

import com.hirshi001.quicgdx.SendBudget;
import com.hirshi001.quicgdx.engine.EngineSendBudget;
import com.hirshi001.quicgdx.SendScheduler;
import java.util.AbstractList;
import java.util.List;
import java.util.RandomAccess;
import java.util.ArrayList;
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
	private SendScheduler scheduler;
	private final ReadyStreams readyStreams = new ReadyStreams();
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
		if (scheduler != null) connection.setSendScheduler(this::firstToSend);
	}

	@Override
	public void setSendScheduler (SendScheduler scheduler) {
		this.scheduler = scheduler;
		if (connection != null) {
			connection.setSendScheduler(scheduler == null ? null : this::firstToSend);
		}
	}

	/** The engine's scheduler: asks the application's, in terms of the streams the application knows. */
	private EngineSendBudget firstToSend (EngineConnection connection, List<EngineStream> ready, boolean datagramWaiting,
		int remaining) {
		SendScheduler current = scheduler;
		if (current == null) return null;
		readyStreams.ready = ready;
		SendBudget answer;
		try {
			answer = current.next(this, readyStreams, datagramWaiting, remaining);
		} finally {
			readyStreams.ready = null;
		}
		if (answer == null) return null;
		QuicStream chosen = answer.stream();
		if (chosen == null) return answer.holds() ? EngineSendBudget.hold() : null;
		if (!(chosen instanceof QuicStreamAdapter) || chosen.connection() != this) return null;
		EngineStream engineStream = ((QuicStreamAdapter)chosen).stream;
		if (engineStream == null) return null;
		EngineSendBudget result = answer.limit() > 0 ? EngineSendBudget.of(answer.limit(), engineStream)
			: EngineSendBudget.of(engineStream);
		return answer.holds() ? result.thenHold() : result;
	}

	/**
	 * The engine's list of streams, seen as the application's: each stream's user object is its adapter. Nothing is copied,
	 * which matters as the scheduler is asked for every packet, and often several times.
	 */
	private static final class ReadyStreams extends AbstractList<QuicStream> implements RandomAccess {
		List<EngineStream> ready;

		@Override
		public QuicStream get (int index) {
			return (QuicStream)ready.get(index).getUserObject();
		}

		@Override
		public int size () {
			return ready.size();
		}

		@Override
		public int indexOf (Object stream) {
			for (int i = 0, n = ready.size(); i < n; i++)
				if (ready.get(i).getUserObject() == stream) return i;
			return -1;
		}

		@Override
		public boolean contains (Object stream) {
			return indexOf(stream) >= 0;
		}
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
		stream.stream.setUserObject(stream);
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
		stream.setUserObject(adapter);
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

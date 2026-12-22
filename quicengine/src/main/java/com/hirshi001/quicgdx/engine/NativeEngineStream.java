package com.hirshi001.quicgdx.engine;

import java.util.Arrays;

import com.hirshi001.quicgdx.ngtcp2.NativeConnection;

/** A stream of an {@link NativeEngineConnection}. */
final class NativeEngineStream implements EngineStream, EngineSendBudget.Holder {
	private final EngineSendBudget sendBudget = new EngineSendBudget();

	@Override
	public EngineSendBudget sendBudget () {
		return sendBudget;
	}

	private Object userObject;
	/** How much was waiting to be sent when the scheduler was last shown this stream. */
	long unsent;
	/** The ID of a stream this side has asked for but the peer does not yet allow, so that QUIC has not been told of it. */
	static final long NOT_OPEN = -1;

	private final NativeEngineConnection connection;
	private final boolean bidirectional;
	private final boolean local;
	long id;
	EngineStreamListener listener;

	/** What has been written to a stream that is not open yet. */
	private byte[] pending;
	private int pendingLength;

	/** This side has finished or reset its sending. */
	private boolean writeEnded;
	private boolean finished;
	/** The peer has asked this side to stop sending. */
	boolean stoppedByPeer;
	/** This side no longer wants what the peer sends. */
	boolean readStopped;
	/** The stream no longer exists, either because it ended in both directions or because its connection closed. */
	boolean gone;

	NativeEngineStream (NativeEngineConnection connection, long id, boolean bidirectional, boolean local, EngineStreamListener listener) {
		this.connection = connection;
		this.id = id;
		this.bidirectional = bidirectional;
		this.local = local;
		this.listener = listener;
	}

	@Override
	public EngineConnection connection () {
		return connection;
	}

	@Override
	public long id () {
		return id;
	}

	@Override
	public boolean isBidirectional () {
		return bidirectional;
	}

	@Override
	public boolean isLocal () {
		return local;
	}

	@Override
	public Object getUserObject () {
		return userObject;
	}

	@Override
	public void setUserObject (Object userObject) {
		this.userObject = userObject;
	}

	@Override
	public void setListener (EngineStreamListener listener) {
		this.listener = listener;
	}

	/** Whether native calls for this stream are possible: it is known to QUIC and its connection still exists. */
	private boolean isLive () {
		return id != NOT_OPEN && !gone && connection.handle != 0;
	}

	@Override
	public void write (byte[] data, int offset, int length) {
		if (offset < 0 || length < 0 || offset + length > data.length)
			throw new IndexOutOfBoundsException("offset " + offset + ", length " + length + ", array " + data.length);
		if (!local && !bidirectional) throw new IllegalStateException("The peer opened this stream as one-way");
		if (writeEnded) throw new IllegalStateException("The stream has been finished or reset");
		// Data for a stream the peer has stopped, or that has gone with its connection, has nowhere to go.
		if (gone || stoppedByPeer || length == 0) return;
		if (id == NOT_OPEN) {
			if (pending == null) pending = new byte[Math.max(length, 256)];
			if (pendingLength + length > pending.length)
				pending = Arrays.copyOf(pending, Math.max(pendingLength + length, pending.length * 2));
			System.arraycopy(data, offset, pending, pendingLength, length);
			pendingLength += length;
		} else if (isLive()) {
			NativeConnection.streamWrite(connection.handle, id, data, offset, length);
			connection.touch();
		}
	}

	@Override
	public long bufferedBytes () {
		if (id == NOT_OPEN) return pendingLength;
		return isLive() ? NativeConnection.streamBuffered(connection.handle, id) : 0;
	}

	@Override
	public void finish () {
		if (writeEnded || (!local && !bidirectional)) return;
		writeEnded = true;
		finished = true;
		if (isLive()) {
			NativeConnection.streamFinish(connection.handle, id);
			connection.touch();
		}
	}

	@Override
	public void reset (long errorCode) {
		if (errorCode < 0) throw new IllegalArgumentException("errorCode must not be negative: " + errorCode);
		if (writeEnded || (!local && !bidirectional)) return;
		writeEnded = true;
		pending = null;
		pendingLength = 0;
		if (id == NOT_OPEN) {
			// The peer never heard of the stream, so there is nothing to reset.
			connection.abandonPendingStream(this);
		} else if (isLive()) {
			NativeConnection.streamReset(connection.handle, id, errorCode);
			connection.touch();
		}
	}

	@Override
	public void stopReading (long errorCode) {
		if (errorCode < 0) throw new IllegalArgumentException("errorCode must not be negative: " + errorCode);
		if (readStopped || (local && !bidirectional)) return;
		readStopped = true;
		if (isLive()) {
			NativeConnection.streamStopReading(connection.handle, id, errorCode);
			connection.touch();
		}
	}

	/** Tells QUIC about everything done to the stream while it was waiting to be opened. */
	void opened (long id) {
		this.id = id;
		if (pendingLength > 0) NativeConnection.streamWrite(connection.handle, id, pending, 0, pendingLength);
		pending = null;
		pendingLength = 0;
		if (finished) NativeConnection.streamFinish(connection.handle, id);
		if (readStopped && bidirectional) NativeConnection.streamStopReading(connection.handle, id, 0);
		connection.touch();
	}
}

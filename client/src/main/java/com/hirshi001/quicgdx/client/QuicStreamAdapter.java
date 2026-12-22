package com.hirshi001.quicgdx.client;

import com.hirshi001.quicgdx.SendBudget;
import com.hirshi001.quicgdx.QuicConnection;
import com.hirshi001.quicgdx.QuicStream;
import com.hirshi001.quicgdx.StreamListener;
import com.hirshi001.quicgdx.engine.EngineStream;
import com.hirshi001.quicgdx.engine.EngineStreamListener;

/** Presents a stream of the QUIC engine as a {@link QuicStream}. */
final class QuicStreamAdapter implements QuicStream, EngineStreamListener, SendBudget.Holder {
	private final SendBudget sendBudget = new SendBudget();

	@Override
	public SendBudget sendBudget () {
		return sendBudget;
	}

	private final QuicConnectionAdapter connection;
	EngineStream stream;
	StreamListener listener;

	QuicStreamAdapter (QuicConnectionAdapter connection, EngineStream stream, StreamListener listener) {
		this.connection = connection;
		this.stream = stream;
		this.listener = listener;
	}

	@Override
	public QuicConnection connection () {
		return connection;
	}

	@Override
	public boolean isBidirectional () {
		return stream.isBidirectional();
	}

	@Override
	public boolean isLocal () {
		return stream.isLocal();
	}

	@Override
	public void setListener (StreamListener listener) {
		this.listener = listener;
	}

	@Override
	public void write (byte[] data, int offset, int length) {
		stream.write(data, offset, length);
	}

	private Object userObject;

	@Override
	public Object getUserObject () {
		return userObject;
	}

	@Override
	public void setUserObject (Object userObject) {
		this.userObject = userObject;
	}

	@Override
	public long bufferedBytes () {
		return stream.bufferedBytes();
	}

	@Override
	public void finish () {
		stream.finish();
	}

	@Override
	public void reset (int errorCode) {
		stream.reset(errorCode);
	}

	@Override
	public void stopReading (int errorCode) {
		stream.stopReading(errorCode);
	}

	@Override
	public void onData (EngineStream stream, byte[] data, int offset, int length) {
		if (listener != null) listener.onData(this, data, offset, length);
	}

	@Override
	public void onFinished (EngineStream stream) {
		if (listener != null) listener.onFinished(this);
	}

	@Override
	public void onReset (EngineStream stream, long errorCode) {
		if (listener != null) listener.onReset(this, QuicConnectionAdapter.toInt(errorCode));
	}

	@Override
	public void onStopped (EngineStream stream, long errorCode) {
		if (listener != null) listener.onStopped(this, QuicConnectionAdapter.toInt(errorCode));
	}
}

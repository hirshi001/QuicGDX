package com.hirshi001.quicgdx.webtransport;

import java.io.ByteArrayOutputStream;

import com.hirshi001.quicgdx.engine.EngineStream;
import com.hirshi001.quicgdx.engine.EngineStreamListener;

/** A stream of a {@link WtSession}: a QUIC stream, past the few bytes at its start that say which session it is for. */
final class WtStream implements WebTransportStream, WebTransportSendBudget.Holder {
	private final WebTransportSendBudget sendBudget = new WebTransportSendBudget();

	@Override
	public WebTransportSendBudget sendBudget () {
		return sendBudget;
	}

	private final Http3Connection http3;
	EngineStream engineStream;
	private final boolean local;
	/** Null for a stream that has arrived ahead of its session. */
	WtSession session;
	WebTransportStreamListener listener;

	/** While {@link #session} is null: the ID of the session being waited for, and what has arrived in the meantime. */
	long waitingFor = -1;
	private ByteArrayOutputStream waitingData;
	private boolean waitingFinished;

	private Object userObject;
	private boolean readDone, writeDone;
	private boolean readStopped;
	/** The stream is over: it was turned away, or its session ended. */
	private boolean gone;

	WtStream (Http3Connection http3, EngineStream engineStream, boolean local) {
		this.http3 = http3;
		this.engineStream = engineStream;
		this.local = local;
		// How the stream is found again when the engine asks which of its streams to send from.
		if (engineStream != null) engineStream.setUserObject(this);
	}

	@Override
	public Object getUserObject () {
		return userObject;
	}

	@Override
	public void setUserObject (Object userObject) {
		this.userObject = userObject;
	}

	/** For a stream this side opens: what to give the engine as the stream's listener. */
	EngineStreamListener events () {
		return new EngineStreamListener() {
			@Override
			public void onData (EngineStream stream, byte[] data, int offset, int length) {
				received(data, offset, length);
			}

			@Override
			public void onFinished (EngineStream stream) {
				peerFinished();
			}

			@Override
			public void onReset (EngineStream stream, long errorCode) {
				peerReset(errorCode);
			}

			@Override
			public void onStopped (EngineStream stream, long errorCode) {
				peerStopped(errorCode);
			}
		};
	}

	/** For a one-way stream this side opened, on which nothing will ever arrive. */
	void neverRead () {
		readDone = true;
	}

	// --- What the peer does ---

	void received (byte[] data, int offset, int length) {
		if (gone || readStopped) return;
		if (session == null) {
			if (waitingData == null) waitingData = new ByteArrayOutputStream();
			if (waitingData.size() + length > Http3Connection.MAX_WAITING_STREAM_BYTES) {
				http3.stopWaiting(this);
				reject(WebTransportErrors.BUFFERED_STREAM_REJECTED);
				return;
			}
			waitingData.write(data, offset, length);
		} else if (listener != null) {
			listener.onData(this, data, offset, length);
		}
	}

	void peerFinished () {
		if (gone) return;
		if (session == null) {
			waitingFinished = true;
			return;
		}
		boolean report = !readStopped && listener != null;
		readDone();
		if (report) listener.onFinished(this);
	}

	void peerReset (long http3Code) {
		if (gone) return;
		if (session == null) {
			// Given up on before anyone knew of it.
			http3.stopWaiting(this);
			gone = true;
			engineStream.reset(WebTransportErrors.SESSION_GONE);
			return;
		}
		boolean report = !readStopped && listener != null;
		readDone();
		if (report) listener.onReset(this, WebTransportErrors.fromHttp3(http3Code));
	}

	void peerStopped (long http3Code) {
		if (gone || session == null) return;
		boolean report = listener != null;
		// The engine resets the stream in answer, so nothing more can be sent.
		writeDone();
		if (report) listener.onStopped(this, WebTransportErrors.fromHttp3(http3Code));
	}

	// --- What the session does ---

	/** The session this stream is for has it now. A null listener means the application does not want the stream. */
	void adopted (WebTransportStreamListener listener) {
		this.listener = listener;
		if (!isBidirectional()) writeDone = true;
		if (listener == null) {
			stopReading(0);
			reset(0);
			return;
		}
		if (waitingData != null) {
			byte[] data = waitingData.toByteArray();
			waitingData = null;
			if (data.length > 0) received(data, 0, data.length);
		}
		if (waitingFinished) peerFinished();
	}

	/** Turns away a stream that no session will ever take. */
	void reject (long http3Code) {
		gone = true;
		waitingData = null;
		engineStream.stopReading(http3Code);
		engineStream.reset(http3Code);
	}

	void sessionGone (boolean tellPeer) {
		if (gone) return;
		gone = true;
		if (tellPeer) {
			if (!readDone) engineStream.stopReading(WebTransportErrors.SESSION_GONE);
			if (!writeDone) engineStream.reset(WebTransportErrors.SESSION_GONE);
		}
	}

	private void readDone () {
		readDone = true;
		if (writeDone && session != null) session.streamDone(this);
	}

	private void writeDone () {
		writeDone = true;
		if (readDone && session != null) session.streamDone(this);
	}

	// --- WebTransportStream ---

	@Override
	public WebTransportSession session () {
		return session;
	}

	@Override
	public boolean isBidirectional () {
		return engineStream.isBidirectional();
	}

	@Override
	public boolean isLocal () {
		return local;
	}

	@Override
	public void setListener (WebTransportStreamListener listener) {
		this.listener = listener;
	}

	@Override
	public void write (byte[] data, int offset, int length) {
		if (!local && !isBidirectional()) throw new IllegalStateException("The peer opened this stream as one-way");
		if (gone) return;
		engineStream.write(data, offset, length);
	}

	@Override
	public long bufferedBytes () {
		return gone ? 0 : engineStream.bufferedBytes();
	}

	@Override
	public void finish () {
		if (gone || writeDone) return;
		engineStream.finish();
		writeDone();
	}

	@Override
	public void reset (long errorCode) {
		WebTransportErrors.check(errorCode);
		if (gone || writeDone) return;
		engineStream.reset(WebTransportErrors.toHttp3(errorCode));
		writeDone();
	}

	@Override
	public void stopReading (long errorCode) {
		WebTransportErrors.check(errorCode);
		if (gone || readStopped || readDone) return;
		readStopped = true;
		engineStream.stopReading(WebTransportErrors.toHttp3(errorCode));
		readDone();
	}
}

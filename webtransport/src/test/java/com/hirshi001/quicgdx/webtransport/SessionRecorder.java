package com.hirshi001.quicgdx.webtransport;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

import com.hirshi001.quicgdx.engine.EngineCloseReason;

/** A session listener that remembers everything it is told. */
class SessionRecorder implements WebTransportSessionListener {
	static class StreamRecord implements WebTransportStreamListener {
		WebTransportStream stream;
		final ByteArrayOutputStream data = new ByteArrayOutputStream();
		boolean finished;
		Long resetCode;
		Long stoppedCode;
		boolean echo;

		@Override
		public void onData (WebTransportStream stream, byte[] bytes, int offset, int length) {
			data.write(bytes, offset, length);
			if (echo) stream.write(bytes, offset, length);
		}

		@Override
		public void onFinished (WebTransportStream stream) {
			finished = true;
			if (echo) stream.finish();
		}

		@Override
		public void onReset (WebTransportStream stream, long errorCode) {
			resetCode = errorCode;
		}

		@Override
		public void onStopped (WebTransportStream stream, long errorCode) {
			stoppedCode = errorCode;
		}
	}

	WebTransportSession session;
	EngineCloseReason closed;
	final List<StreamRecord> streams = new ArrayList<>();
	final List<byte[]> datagrams = new ArrayList<>();
	boolean echoStreams;
	boolean refuseStreams;

	@Override
	public WebTransportStreamListener onStreamOpened (WebTransportSession session, WebTransportStream stream) {
		if (refuseStreams) return null;
		StreamRecord record = new StreamRecord();
		record.stream = stream;
		record.echo = echoStreams && stream.isBidirectional();
		streams.add(record);
		return record;
	}

	@Override
	public void onDatagram (WebTransportSession session, byte[] data, int offset, int length) {
		byte[] copy = new byte[length];
		System.arraycopy(data, offset, copy, 0, length);
		datagrams.add(copy);
	}

	@Override
	public void onClosed (WebTransportSession session, EngineCloseReason reason) {
		closed = reason;
	}
}

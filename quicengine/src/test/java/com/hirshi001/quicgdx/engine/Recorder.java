package com.hirshi001.quicgdx.engine;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;


/** A connection listener that remembers everything it is told, and treats every incoming stream as configured. */
class Recorder implements EngineConnectionListener {
	/** What one stream was told. */
	static class StreamRecord implements EngineStreamListener {
		EngineStream stream;
		final ByteArrayOutputStream data = new ByteArrayOutputStream();
		boolean finished;
		Long resetCode;
		Long stoppedCode;
		/** Whether to send back whatever arrives, and finish when the peer does. */
		boolean echo;

		@Override
		public void onData (EngineStream stream, byte[] bytes, int offset, int length) {
			data.write(bytes, offset, length);
			if (echo) stream.write(bytes, offset, length);
		}

		@Override
		public void onFinished (EngineStream stream) {
			finished = true;
			if (echo) stream.finish();
		}

		@Override
		public void onReset (EngineStream stream, long errorCode) {
			resetCode = errorCode;
		}

		@Override
		public void onStopped (EngineStream stream, long errorCode) {
			stoppedCode = errorCode;
		}
	}

	EngineConnection connection;
	boolean connected;
	EngineCloseReason closed;
	final List<StreamRecord> streams = new ArrayList<>();
	final List<byte[]> datagrams = new ArrayList<>();
	/** Whether incoming streams are echoed back. Only applies to bidirectional ones. */
	boolean echoStreams;
	/** Whether incoming streams are refused. */
	boolean refuseStreams;

	@Override
	public void onConnected (EngineConnection connection) {
		this.connection = connection;
		connected = true;
	}

	@Override
	public EngineStreamListener onStreamOpened (EngineConnection connection, EngineStream stream) {
		if (refuseStreams) return null;
		StreamRecord record = new StreamRecord();
		record.stream = stream;
		record.echo = echoStreams && stream.isBidirectional();
		streams.add(record);
		return record;
	}

	@Override
	public void onDatagram (EngineConnection connection, byte[] data, int offset, int length) {
		byte[] copy = new byte[length];
		System.arraycopy(data, offset, copy, 0, length);
		datagrams.add(copy);
	}

	@Override
	public void onClosed (EngineConnection connection, EngineCloseReason reason) {
		closed = reason;
	}
}

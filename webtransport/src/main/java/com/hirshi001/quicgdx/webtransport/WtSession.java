package com.hirshi001.quicgdx.webtransport;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;

import com.hirshi001.quicgdx.engine.EngineCloseReason;
import com.hirshi001.quicgdx.engine.EngineConnection;
import com.hirshi001.quicgdx.engine.EngineStream;

/** A session of an {@link Http3Connection}. */
final class WtSession implements WebTransportSession {
	private final Http3Connection http3;
	/** The stream the session was asked for on, whose ID is the session's. Null on a client until the request is sent. */
	EngineStream requestStream;
	WebTransportSendScheduler scheduler;
	private final String authority, path, origin;
	WebTransportSessionListener listener;
	private Object userObject;

	boolean established;
	boolean closed;
	/** The streams that have not yet ended in both directions. */
	private final HashSet<WtStream> streams = new HashSet<>();
	private byte[] datagram = new byte[1500];

	WtSession (Http3Connection http3, EngineStream requestStream, String authority, String path, String origin) {
		this.http3 = http3;
		this.requestStream = requestStream;
		this.authority = authority;
		this.path = path;
		this.origin = origin;
	}

	long id () {
		return requestStream == null ? -1 : requestStream.id();
	}

	@Override
	public String authority () {
		return authority;
	}

	@Override
	public String path () {
		return path;
	}

	@Override
	public String origin () {
		return origin;
	}

	@Override
	public EngineConnection connection () {
		return http3.connection;
	}

	@Override
	public boolean isOpen () {
		return established && !closed;
	}

	@Override
	public WebTransportStream openStream (boolean bidirectional, WebTransportStreamListener listener) {
		if (!isOpen()) throw new IllegalStateException("The session is not open");
		WtStream stream = new WtStream(http3, null, true);
		stream.session = this;
		stream.listener = listener;
		EngineStream engineStream = http3.connection.openStream(bidirectional, stream.events());
		stream.engineStream = engineStream;
		engineStream.setUserObject(stream);
		if (!bidirectional) stream.neverRead();
		// Every stream of a session starts by saying what it is and which session it is for.
		ByteArrayOutputStream header = new ByteArrayOutputStream();
		ByteQueue.putVarint(header, bidirectional ? Http3Connection.FRAME_WEBTRANSPORT_STREAM : Http3Connection.STREAM_WEBTRANSPORT);
		ByteQueue.putVarint(header, id());
		engineStream.write(header.toByteArray(), 0, header.size());
		streams.add(stream);
		return stream;
	}

	/** Makes a stream the peer opened part of the session, and tells the application of it. */
	void adopt (WtStream stream) {
		stream.session = this;
		streams.add(stream);
		stream.adopted(listener == null ? null : listener.onStreamOpened(this, stream));
	}

	void streamDone (WtStream stream) {
		streams.remove(stream);
	}

	@Override
	public boolean sendDatagram (byte[] data, int offset, int length) {
		if (offset < 0 || length < 0 || offset + length > data.length)
			throw new IndexOutOfBoundsException("offset " + offset + ", length " + length + ", array " + data.length);
		if (!isOpen()) return false;
		long quarter = id() / 4;
		int prefix = ByteQueue.varintSize(quarter);
		if (datagram.length < prefix + length) datagram = new byte[prefix + length];
		for (int i = 0; i < prefix; i++)
			datagram[i] = (byte)(quarter >>> (8 * (prefix - 1 - i)));
		// The top two bits of the first byte say how many bytes the number takes.
		switch (prefix) {
		case 2:
			datagram[0] |= 0x40;
			break;
		case 4:
			datagram[0] |= (byte)0x80;
			break;
		case 8:
			datagram[0] |= (byte)0xC0;
			break;
		default:
			// One byte: both bits stay clear.
		}
		System.arraycopy(data, offset, datagram, prefix, length);
		return http3.connection.sendDatagram(datagram, 0, prefix + length);
	}

	@Override
	public int maxDatagramSize () {
		if (!isOpen()) return 0;
		return Math.max(0, http3.connection.maxDatagramSize() - ByteQueue.varintSize(id() / 4));
	}

	@Override
	public void close (long errorCode, String reason) {
		WebTransportErrors.check(errorCode);
		byte[] message = (reason == null ? "" : reason).getBytes(StandardCharsets.UTF_8);
		if (message.length > 1024) throw new IllegalArgumentException("reason must be at most 1024 bytes as UTF-8");
		if (closed) return;
		if (established) {
			ByteArrayOutputStream capsule = new ByteArrayOutputStream();
			ByteQueue.putVarint(capsule, Http3Connection.CAPSULE_CLOSE_SESSION);
			ByteQueue.putVarint(capsule, 4 + message.length);
			for (int shift = 24; shift >= 0; shift -= 8)
				capsule.write((int)(errorCode >>> shift) & 0xFF);
			capsule.write(message, 0, message.length);
			ByteArrayOutputStream frame = new ByteArrayOutputStream();
			ByteQueue.putVarint(frame, Http3Connection.FRAME_DATA);
			ByteQueue.putVarint(frame, capsule.size());
			frame.write(capsule.toByteArray(), 0, capsule.size());
			requestStream.write(frame.toByteArray(), 0, frame.size());
			requestStream.finish();
		} else if (requestStream != null) {
			requestStream.reset(Http3Error.NO_ERROR);
			requestStream.stopReading(Http3Error.NO_ERROR);
		}
		ended(new EngineCloseReason(EngineCloseReason.Kind.APPLICATION, false, errorCode, reason), true);
	}

	void closedByPeer (long errorCode, String message) {
		if (closed) return;
		requestStream.finish();
		ended(new EngineCloseReason(EngineCloseReason.Kind.APPLICATION, true, errorCode, message), true);
	}

	/** The acceptor turned the session down. Whatever it did with the session in the meantime is undone. */
	void refused () {
		if (closed) return;
		closed = true;
		established = false;
		http3.sessionEnded(this);
		abandonStreams(true);
	}

	/**
	 * Ends the session and tells its listener.
	 *
	 * @param connectionAlive whether the connection is still there, so that the peer can be told its streams are over
	 */
	void ended (EngineCloseReason reason, boolean connectionAlive) {
		if (closed) return;
		closed = true;
		http3.sessionEnded(this);
		abandonStreams(connectionAlive);
		if (listener != null) listener.onClosed(this, reason);
	}

	private void abandonStreams (boolean tellPeer) {
		for (WtStream stream : new ArrayList<>(streams))
			stream.sessionGone(tellPeer);
		streams.clear();
	}

	@Override
	public void setSendScheduler (WebTransportSendScheduler scheduler) {
		this.scheduler = scheduler;
		http3.schedulingChanged();
	}

	@Override
	public Object getUserObject () {
		return userObject;
	}

	@Override
	public void setUserObject (Object userObject) {
		this.userObject = userObject;
	}
}

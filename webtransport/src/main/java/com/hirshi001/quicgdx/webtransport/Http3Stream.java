package com.hirshi001.quicgdx.webtransport;

import java.nio.charset.StandardCharsets;

import com.hirshi001.quicgdx.engine.EngineStream;
import com.hirshi001.quicgdx.engine.EngineStreamListener;

/**
 * Reads one QUIC stream of an HTTP/3 connection. What a stream is for is only known once its first bytes arrive, so this
 * starts by working that out, and then either reads HTTP/3 frames or hands everything on to a WebTransport stream.
 */
final class Http3Stream implements EngineStreamListener {
	/** Not yet known what the stream is. */
	static final int HEAD = 0;
	/** A WebTransport stream whose session ID has not yet all arrived. */
	static final int WEBTRANSPORT_HEAD = 1;
	/** A WebTransport stream: everything is the application's. */
	static final int WEBTRANSPORT = 2;
	/** The peer's control stream: its settings, then little of interest. */
	static final int CONTROL = 3;
	/** A request and its response, which for a session's request stays open and carries capsules. */
	static final int REQUEST = 4;
	/** Nothing more on the stream matters. */
	static final int IGNORE = 5;

	private final Http3Connection http3;
	EngineStream stream;
	private int kind;
	private ByteQueue in = new ByteQueue();

	private WtStream webTransport;

	private boolean settingsSeen;
	private boolean headersSeen;
	/** For a request stream: the session it opened. */
	WtSession session;
	private final ByteQueue capsules = new ByteQueue();

	private long frameType;
	private byte[] framePayload;

	Http3Stream (Http3Connection http3, int kind) {
		this.http3 = http3;
		this.kind = kind;
	}

	void ignoreRest () {
		kind = IGNORE;
		in = null;
	}

	@Override
	public void onData (EngineStream stream, byte[] data, int offset, int length) {
		if (kind == IGNORE) return;
		if (kind == WEBTRANSPORT) {
			webTransport.received(data, offset, length);
			return;
		}
		in.add(data, offset, length);
		try {
			process();
		} catch (Http3Error error) {
			ignoreRest();
			http3.fail(error);
		}
	}

	private void process () {
		while (true) {
			switch (kind) {
			case HEAD: {
				long type = in.peekVarint(0);
				if (type < 0) return;
				if (!stream.isBidirectional()) {
					in.skip(in.varintLength);
					if (type == Http3Connection.STREAM_CONTROL) {
						if (http3.peerControlStreamSeen)
							throw new Http3Error(Http3Error.STREAM_CREATION_ERROR, "The peer opened a second control stream");
						http3.peerControlStreamSeen = true;
						kind = CONTROL;
					} else if (type == Http3Connection.STREAM_WEBTRANSPORT) {
						kind = WEBTRANSPORT_HEAD;
					} else if (type == Http3Connection.STREAM_QPACK_ENCODER || type == Http3Connection.STREAM_QPACK_DECODER) {
						// The peer was told not to send anything that matters on these.
						ignoreRest();
					} else {
						// A kind of stream this does not know, which HTTP/3 says to turn away without fuss.
						stream.stopReading(Http3Error.STREAM_CREATION_ERROR);
						ignoreRest();
					}
				} else if (type == Http3Connection.FRAME_WEBTRANSPORT_STREAM) {
					in.skip(in.varintLength);
					kind = WEBTRANSPORT_HEAD;
				} else if (http3.client) {
					throw new Http3Error(Http3Error.STREAM_CREATION_ERROR, "The server opened a request stream");
				} else {
					kind = REQUEST;
				}
				break;
			}
			case WEBTRANSPORT_HEAD: {
				long sessionId = in.peekVarint(0);
				if (sessionId < 0) return;
				in.skip(in.varintLength);
				byte[] rest = in.take(in.size());
				in = null;
				kind = WEBTRANSPORT;
				webTransport = new WtStream(http3, stream, false);
				http3.route(webTransport, sessionId);
				if (rest.length > 0) webTransport.received(rest, 0, rest.length);
				return;
			}
			case CONTROL:
				if (!nextFrame()) return;
				if (!settingsSeen) {
					if (frameType != Http3Connection.FRAME_SETTINGS)
						throw new Http3Error(Http3Error.MISSING_SETTINGS, "The peer's control stream does not start with its settings");
					settingsSeen = true;
					http3.onPeerSettings(framePayload);
				} else if (frameType == Http3Connection.FRAME_SETTINGS || frameType == Http3Connection.FRAME_DATA
					|| frameType == Http3Connection.FRAME_HEADERS) {
					throw new Http3Error(Http3Error.FRAME_UNEXPECTED, "A frame on the peer's control stream does not belong there");
				}
				break;
			case REQUEST:
				if (!nextFrame()) return;
				if (frameType == Http3Connection.FRAME_HEADERS) {
					if (headersSeen) break;
					headersSeen = true;
					if (http3.client)
						http3.onResponse(this, Qpack.decode(framePayload));
					else
						http3.onRequest(this, Qpack.decode(framePayload));
				} else if (frameType == Http3Connection.FRAME_DATA) {
					if (!headersSeen) throw new Http3Error(Http3Error.FRAME_UNEXPECTED, "A request starts with its body");
					if (session != null && session.established) {
						capsules.add(framePayload, 0, framePayload.length);
						readCapsules();
					}
				}
				break;
			default:
				return;
			}
		}
	}

	/** Takes the next frame off the queue if it has all arrived. */
	private boolean nextFrame () {
		long type = in.peekVarint(0);
		if (type < 0) return false;
		int header = in.varintLength;
		long length = in.peekVarint(header);
		if (length < 0) return false;
		header += in.varintLength;
		if (length > Http3Connection.MAX_FRAME_SIZE)
			throw new Http3Error(Http3Error.EXCESSIVE_LOAD, "The peer sent a frame of " + length + " bytes");
		if (in.size() < header + length) return false;
		in.skip(header);
		frameType = type;
		framePayload = in.take((int)length);
		return true;
	}

	/** The body of a session's request stream is a series of capsules, of which only the one closing the session matters. */
	private void readCapsules () {
		while (kind == REQUEST) {
			long type = capsules.peekVarint(0);
			if (type < 0) return;
			int header = capsules.varintLength;
			long length = capsules.peekVarint(header);
			if (length < 0) return;
			header += capsules.varintLength;
			if (length > Http3Connection.MAX_FRAME_SIZE)
				throw new Http3Error(Http3Error.MESSAGE_ERROR, "The peer sent a capsule of " + length + " bytes");
			if (capsules.size() < header + length) return;
			capsules.skip(header);
			byte[] payload = capsules.take((int)length);
			if (type != Http3Connection.CAPSULE_CLOSE_SESSION) continue;
			if (payload.length < 4) throw new Http3Error(Http3Error.MESSAGE_ERROR, "The capsule closing the session is cut short");
			long code = ((payload[0] & 0xFFL) << 24) | ((payload[1] & 0xFF) << 16) | ((payload[2] & 0xFF) << 8)
				| (payload[3] & 0xFF);
			String message = new String(payload, 4, Math.min(payload.length - 4, 1024), StandardCharsets.UTF_8);
			WtSession closing = session;
			ignoreRest();
			closing.closedByPeer(code, message);
		}
	}

	@Override
	public void onFinished (EngineStream stream) {
		ended();
		if (webTransport != null) webTransport.peerFinished();
	}

	@Override
	public void onReset (EngineStream stream, long errorCode) {
		ended();
		if (webTransport != null) webTransport.peerReset(errorCode);
	}

	/** The peer will send no more on the stream. */
	private void ended () {
		if (kind == CONTROL) {
			ignoreRest();
			http3.fail(new Http3Error(Http3Error.CLOSED_CRITICAL_STREAM, "The peer closed its control stream"));
		} else if (kind == REQUEST && session != null) {
			// The session lasts as long as its request does; ending the one without a word ends the other.
			WtSession closing = session;
			ignoreRest();
			closing.closedByPeer(0, "");
		}
	}

	@Override
	public void onStopped (EngineStream stream, long errorCode) {
		if (webTransport != null) webTransport.peerStopped(errorCode);
	}
}

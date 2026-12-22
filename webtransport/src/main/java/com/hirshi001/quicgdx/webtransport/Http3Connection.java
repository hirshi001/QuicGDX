package com.hirshi001.quicgdx.webtransport;

import com.hirshi001.quicgdx.engine.EngineSendBudget;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.AbstractList;
import java.util.List;
import java.util.RandomAccess;

import com.hirshi001.quicgdx.engine.EngineCloseReason;
import com.hirshi001.quicgdx.engine.EngineConnection;
import com.hirshi001.quicgdx.engine.EngineConnectionListener;
import com.hirshi001.quicgdx.engine.EngineStream;
import com.hirshi001.quicgdx.engine.EngineStreamListener;

/**
 * One QUIC connection speaking HTTP/3, to the small extent WebTransport needs: the exchange of settings, and the one request
 * and response that open a session. After that the connection's streams and datagrams belong to the session.
 * <p>
 * Both ends are implemented. The client end exists so that the server end can be tested without a browser.
 */
final class Http3Connection implements EngineConnectionListener {
	// HTTP/3 unidirectional stream types.
	static final long STREAM_CONTROL = 0x00;
	static final long STREAM_QPACK_ENCODER = 0x02;
	static final long STREAM_QPACK_DECODER = 0x03;
	static final long STREAM_WEBTRANSPORT = 0x54;

	// HTTP/3 frame types.
	static final long FRAME_DATA = 0x00;
	static final long FRAME_HEADERS = 0x01;
	static final long FRAME_SETTINGS = 0x04;
	/** Not a real frame: at the start of a bidirectional stream, marks it as a WebTransport stream. */
	static final long FRAME_WEBTRANSPORT_STREAM = 0x41;

	// Settings.
	static final long SETTING_ENABLE_CONNECT_PROTOCOL = 0x08;
	static final long SETTING_H3_DATAGRAM = 0x33;
	/** What HTTP datagrams were announced with before RFC 9297, which older browsers look for. */
	static final long SETTING_H3_DATAGRAM_DRAFT04 = 0xffd277;
	/** How support for WebTransport is announced, which has changed as its specification was drafted. */
	static final long SETTING_WT_ENABLED = 0x20b8933bL;
	static final long SETTING_WT_MAX_SESSIONS_DRAFT07 = 0xc671706aL;
	static final long SETTING_ENABLE_WEBTRANSPORT_DRAFT02 = 0x2b603742L;

	/** A capsule on a session's request stream that closes the session, with a code and a message. */
	static final long CAPSULE_CLOSE_SESSION = 0x2843;

	/** No frame this layer reads has any business being larger. */
	static final int MAX_FRAME_SIZE = 64 * 1024;
	/** How many streams, and how much on each, are kept while waiting for the session they belong to. */
	private static final int MAX_WAITING_STREAMS = 32;
	static final int MAX_WAITING_STREAM_BYTES = 64 * 1024;

	final boolean client;
	private final WebTransportAcceptor acceptor;
	EngineConnection connection;

	private boolean started;
	boolean peerControlStreamSeen;
	private boolean peerSettingsSeen;
	private boolean peerSupportsWebTransport;
	/** The highest ID of the request streams seen so far. A session with a lower ID has either been handled or never will be. */
	private long highestRequestSeen = -1;

	/** The one session, from when it is asked for until it ends. */
	WtSession session;
	/** Streams that arrived ahead of the request opening their session. */
	private final List<WtStream> waiting = new ArrayList<>();

	// Client only.
	private String requestAuthority, requestPath, requestOrigin;
	String requestProtocol = "webtransport-h3";
	private boolean requestSent;

	Http3Connection (boolean client, WebTransportAcceptor acceptor) {
		this.client = client;
		this.acceptor = acceptor;
	}

	/** Opens this side's control stream and announces its settings. */
	void start (EngineConnection connection) {
		this.connection = connection;
		if (started) return;
		started = true;

		ByteArrayOutputStream settings = new ByteArrayOutputStream();
		putSetting(settings, SETTING_H3_DATAGRAM, 1);
		putSetting(settings, SETTING_H3_DATAGRAM_DRAFT04, 1);
		if (!client) {
			putSetting(settings, SETTING_ENABLE_CONNECT_PROTOCOL, 1);
			// Whichever draft the client follows, it finds the announcement it is looking for.
			putSetting(settings, SETTING_WT_ENABLED, 1);
			putSetting(settings, SETTING_WT_MAX_SESSIONS_DRAFT07, 1);
			putSetting(settings, SETTING_ENABLE_WEBTRANSPORT_DRAFT02, 1);
		}
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ByteQueue.putVarint(out, STREAM_CONTROL);
		ByteQueue.putVarint(out, FRAME_SETTINGS);
		ByteQueue.putVarint(out, settings.size());
		out.write(settings.toByteArray(), 0, settings.size());
		// No header compression state is kept, so the two streams that would carry it are not opened.
		EngineStream control = connection.openStream(false, new EngineStreamListener() {
		});
		control.write(out.toByteArray(), 0, out.size());
	}

	private static void putSetting (ByteArrayOutputStream out, long id, long value) {
		ByteQueue.putVarint(out, id);
		ByteQueue.putVarint(out, value);
	}

	/** Ends the connection because the peer broke the protocol. */
	void fail (Http3Error error) {
		connection.close(error.code, error.getMessage());
	}

	// --- Settings ---

	void onPeerSettings (byte[] payload) {
		ByteQueue in = new ByteQueue();
		in.add(payload, 0, payload.length);
		while (in.size() > 0) {
			long id = in.peekVarint(0);
			long value = id < 0 ? -1 : in.peekVarint(in.varintLength);
			if (value < 0) throw new Http3Error(Http3Error.FRAME_ERROR, "The peer's settings are cut short");
			in.skip(ByteQueue.varintSize(id) + in.varintLength);
			if (value != 0 && (id == SETTING_WT_ENABLED || id == SETTING_WT_MAX_SESSIONS_DRAFT07
				|| id == SETTING_ENABLE_WEBTRANSPORT_DRAFT02)) peerSupportsWebTransport = true;
		}
		peerSettingsSeen = true;
		if (client) sendRequest();
	}

	// --- Server: the request that opens a session ---

	void onRequest (Http3Stream request, List<String> headers) {
		EngineStream stream = request.stream;
		highestRequestSeen = Math.max(highestRequestSeen, stream.id());
		String method = null, protocol = null, authority = "", path = "/", origin = null;
		boolean draft02 = false;
		for (int i = 0; i < headers.size(); i += 2) {
			String name = headers.get(i), value = headers.get(i + 1);
			if (name.equals(":method")) method = value;
			else if (name.equals(":protocol")) protocol = value;
			else if (name.equals(":authority")) authority = value;
			else if (name.equals(":path")) path = value;
			else if (name.equals("origin")) origin = value;
			else if (name.equals("sec-webtransport-http3-draft02")) draft02 = true;
		}
		// The name the protocol is asked for by changed while it was being drafted.
		boolean webTransport = "CONNECT".equals(method)
			&& ("webtransport".equals(protocol) || "webtransport-h3".equals(protocol));
		if (!webTransport) {
			respond(stream, "404", false);
			request.ignoreRest();
			return;
		}
		if (session != null) {
			stream.reset(Http3Error.REQUEST_REJECTED);
			stream.stopReading(Http3Error.REQUEST_REJECTED);
			request.ignoreRest();
			return;
		}

		WtSession created = new WtSession(this, stream, authority, path, origin);
		// Open from the start, so that the acceptor can already use it. Streams it opens do not depend on the response.
		created.established = true;
		session = created;
		WebTransportSessionListener listener;
		try {
			listener = acceptor.accept(created);
		} catch (Throwable ex) {
			created.refused();
			respond(stream, "500", false);
			request.ignoreRest();
			throw ex;
		}
		if (listener == null) {
			created.refused();
			respond(stream, "404", false);
			request.ignoreRest();
			return;
		}
		created.listener = listener;
		request.session = created;
		respond(stream, "200", draft02);
		adoptWaitingStreams(created);
	}

	private void respond (EngineStream stream, String status, boolean draft02) {
		byte[] block = draft02 ? Qpack.encode(":status", status, "sec-webtransport-http3-draft", "draft02")
			: Qpack.encode(":status", status);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ByteQueue.putVarint(out, FRAME_HEADERS);
		ByteQueue.putVarint(out, block.length);
		out.write(block, 0, block.length);
		stream.write(out.toByteArray(), 0, out.size());
		// A session's request stream stays open for as long as the session does.
		if (!status.equals("200")) {
			stream.finish();
			stream.stopReading(Http3Error.NO_ERROR);
		}
	}

	// --- Client: asking for a session ---

	/** Asks the server for a session, once the connection is up and the server has said it speaks WebTransport. */
	WtSession openSession (String authority, String path, String origin, WebTransportSessionListener listener) {
		if (!client || session != null) throw new IllegalStateException();
		requestAuthority = authority;
		requestPath = path;
		requestOrigin = origin;
		session = new WtSession(this, null, authority, path, origin);
		session.listener = listener;
		sendRequest();
		return session;
	}

	private void sendRequest () {
		if (requestSent || session == null || !started || !peerSettingsSeen) return;
		requestSent = true;
		if (!peerSupportsWebTransport) {
			session.ended(new EngineCloseReason(EngineCloseReason.Kind.CONNECT_FAILED, true, 0,
				"The server does not support WebTransport"), false);
			return;
		}
		Http3Stream request = new Http3Stream(this, Http3Stream.REQUEST);
		request.session = session;
		EngineStream stream = connection.openStream(true, request);
		request.stream = stream;
		session.requestStream = stream;

		byte[] block = requestOrigin == null
			? Qpack.encode(":method", "CONNECT", ":protocol", requestProtocol, ":scheme", "https", ":authority", requestAuthority,
				":path", requestPath)
			: Qpack.encode(":method", "CONNECT", ":protocol", requestProtocol, ":scheme", "https", ":authority", requestAuthority,
				":path", requestPath, "origin", requestOrigin);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ByteQueue.putVarint(out, FRAME_HEADERS);
		ByteQueue.putVarint(out, block.length);
		out.write(block, 0, block.length);
		stream.write(out.toByteArray(), 0, out.size());
	}

	void onResponse (Http3Stream request, List<String> headers) {
		String status = "";
		for (int i = 0; i < headers.size(); i += 2)
			if (headers.get(i).equals(":status")) status = headers.get(i + 1);
		WtSession pending = session;
		if (pending == null || pending.closed) return;
		if (status.length() == 3 && status.charAt(0) == '2') {
			pending.established = true;
			adoptWaitingStreams(pending);
			return;
		}
		long code = 0;
		try {
			code = Long.parseLong(status);
		} catch (NumberFormatException ignored) {
		}
		request.ignoreRest();
		pending.ended(new EngineCloseReason(EngineCloseReason.Kind.CONNECT_FAILED, true, code,
			"The server refused the session with status " + status), false);
	}

	// --- The order of sending ---

	private final ReadyStreams readyStreams = new ReadyStreams();

	/** Called when a session is given a scheduler, or has it taken away. */
	void schedulingChanged () {
		WtSession current = session;
		connection.setSendScheduler(current != null && current.scheduler != null ? this::firstToSend : null);
	}

	/** The engine's scheduler: asks the session's about the session's streams, and puts HTTP/3's own ahead of them. */
	private EngineSendBudget firstToSend (EngineConnection connection, List<EngineStream> ready, boolean datagramWaiting,
		int remaining) {
		WtSession current = session;
		if (current == null || current.scheduler == null) return null;
		for (int i = 0, n = ready.size(); i < n; i++) {
			EngineStream stream = ready.get(i);
			Object owner = stream.getUserObject();
			// A control stream, or the request that carries the session's own messages: nothing should hold these up.
			if (!(owner instanceof WtStream) || ((WtStream)owner).session != current) return EngineSendBudget.of(stream);
		}
		readyStreams.ready = ready;
		WebTransportSendBudget answer;
		try {
			answer = current.scheduler.next(current, readyStreams, datagramWaiting, remaining);
		} finally {
			readyStreams.ready = null;
		}
		if (answer == null) return null;
		WebTransportStream chosen = answer.stream();
		if (chosen == null) return answer.holds() ? EngineSendBudget.hold() : null;
		if (!(chosen instanceof WtStream) || ((WtStream)chosen).session != current) return null;
		EngineStream engineStream = ((WtStream)chosen).engineStream;
		if (engineStream == null) return null;
		EngineSendBudget result = answer.limit() > 0 ? EngineSendBudget.of(answer.limit(), engineStream)
			: EngineSendBudget.of(engineStream);
		return answer.holds() ? result.thenHold() : result;
	}

	/** The engine's list of streams, seen as the session's: each one's user object is its stream. Not a copy. */
	private static final class ReadyStreams extends AbstractList<WebTransportStream> implements RandomAccess {
		List<EngineStream> ready;

		@Override
		public WebTransportStream get (int index) {
			return (WebTransportStream)ready.get(index).getUserObject();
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

	// --- Streams and datagrams of sessions ---

	/** Finds the session of a stream the peer has opened, whose header has just been read. */
	void route (WtStream stream, long sessionId) {
		// Only streams that a client opened and both sides can send on, which is to say requests, can be sessions.
		if ((sessionId & 3) != 0)
			throw new Http3Error(Http3Error.ID_ERROR, "A stream names a session ID that cannot be one: " + sessionId);
		WtSession current = session;
		if (current != null && current.id() == sessionId && current.established) {
			current.adopt(stream);
		} else if (current != null && current.id() == sessionId) {
			keepWaiting(stream, sessionId);
		} else if (client || sessionId <= highestRequestSeen) {
			stream.reject(WebTransportErrors.SESSION_GONE);
		} else {
			keepWaiting(stream, sessionId);
		}
	}

	private void keepWaiting (WtStream stream, long sessionId) {
		if (waiting.size() >= MAX_WAITING_STREAMS) {
			stream.reject(WebTransportErrors.BUFFERED_STREAM_REJECTED);
			return;
		}
		stream.waitingFor = sessionId;
		waiting.add(stream);
	}

	void stopWaiting (WtStream stream) {
		waiting.remove(stream);
	}

	private void adoptWaitingStreams (WtSession established) {
		if (waiting.isEmpty()) return;
		List<WtStream> mine = new ArrayList<>();
		for (WtStream stream : waiting)
			if (stream.waitingFor == established.id()) mine.add(stream);
		waiting.removeAll(mine);
		for (WtStream stream : mine)
			established.adopt(stream);
	}

	void sessionEnded (WtSession ended) {
		if (session == ended) session = null;
	}

	// --- EngineConnectionListener ---

	@Override
	public void onConnected (EngineConnection connection) {
		start(connection);
		sendRequest();
	}

	@Override
	public EngineStreamListener onStreamOpened (EngineConnection connection, EngineStream stream) {
		Http3Stream incoming = new Http3Stream(this, Http3Stream.HEAD);
		incoming.stream = stream;
		return incoming;
	}

	@Override
	public void onDatagram (EngineConnection connection, byte[] data, int offset, int length) {
		// A datagram starts with a quarter of its session's ID, as one of QUIC's variable-length integers.
		if (length == 0) return;
		int prefix = 1 << ((data[offset] & 0xFF) >> 6);
		if (length < prefix) return;
		long quarter = data[offset] & 0x3F;
		for (int i = 1; i < prefix; i++)
			quarter = (quarter << 8) | (data[offset + i] & 0xFF);
		WtSession current = session;
		// Datagrams that outrun their session, or outlive it, are simply lost, as any datagram may be.
		if (current == null || !current.isOpen() || current.id() != quarter * 4 || current.listener == null) return;
		current.listener.onDatagram(current, data, offset + prefix, length - prefix);
	}

	@Override
	public void onClosed (EngineConnection connection, EngineCloseReason reason) {
		waiting.clear();
		WtSession current = session;
		if (current != null) current.ended(reason, false);
	}
}

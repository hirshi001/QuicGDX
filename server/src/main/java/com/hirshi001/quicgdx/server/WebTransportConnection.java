package com.hirshi001.quicgdx.server;

import com.hirshi001.quicgdx.webtransport.WebTransportSendBudget;
import com.hirshi001.quicgdx.SendBudget;
import com.hirshi001.quicgdx.SendScheduler;
import java.util.AbstractList;
import java.util.List;
import java.util.RandomAccess;
import java.util.ArrayList;
import com.hirshi001.quicgdx.ConnectionListener;
import com.hirshi001.quicgdx.Protocol;
import com.hirshi001.quicgdx.QuicConnection;
import com.hirshi001.quicgdx.QuicStream;
import com.hirshi001.quicgdx.StreamListener;
import com.hirshi001.quicgdx.client.QuicConnectionAdapter;
import com.hirshi001.quicgdx.engine.EngineCloseReason;
import com.hirshi001.quicgdx.webtransport.WebTransportSession;
import com.hirshi001.quicgdx.webtransport.WebTransportSessionListener;
import com.hirshi001.quicgdx.webtransport.WebTransportStream;
import com.hirshi001.quicgdx.webtransport.WebTransportStreamListener;

/** Presents a WebTransport session as a {@link QuicConnection}, so that a game need not care how a client reached it. */
final class WebTransportConnection implements QuicConnection, WebTransportSessionListener {
	private final NativeQuicServer server;
	final WebTransportSession session;
	ConnectionListener listener;
	private Object userObject;

	private SendScheduler scheduler;
	private final ReadyStreams readyStreams = new ReadyStreams();

	private boolean closeRequested;
	long closeErrorCode;
	String closeMessage;

	WebTransportConnection (NativeQuicServer server, WebTransportSession session) {
		this.server = server;
		this.session = session;
	}

	@Override
	public Protocol protocol () {
		return Protocol.WEBTRANSPORT;
	}

	@Override
	public boolean isConnected () {
		return session.isOpen() && !closeRequested;
	}

	@Override
	public QuicStream openStream (boolean bidirectional, StreamListener listener) {
		if (!isConnected()) throw new IllegalStateException("The connection is closed");
		Stream stream = new Stream(listener);
		stream.stream = session.openStream(bidirectional, stream);
		stream.stream.setUserObject(stream);
		return stream;
	}

	@Override
	public boolean sendDatagram (byte[] data, int offset, int length) {
		return !closeRequested && session.sendDatagram(data, offset, length);
	}

	@Override
	public int maxDatagramSize () {
		return closeRequested ? 0 : session.maxDatagramSize();
	}

	@Override
	public void close (int errorCode, String reason) {
		if (errorCode < 0) throw new IllegalArgumentException("errorCode must not be negative: " + errorCode);
		if (closeRequested || !session.isOpen()) return;
		// Carried out by the server's next update, as for a raw QUIC connection, so that the listener is never called from
		// inside this.
		closeRequested = true;
		closeErrorCode = errorCode;
		// WebTransport allows a reason 1024 bytes, which no 250 characters can exceed.
		closeMessage = reason == null ? "" : reason.length() > 250 ? reason.substring(0, 250) : reason;
		server.closeLater(this);
	}

	@Override
	public void setSendScheduler (SendScheduler scheduler) {
		this.scheduler = scheduler;
		session.setSendScheduler(scheduler == null ? null : this::firstToSend);
	}

	/** The session's scheduler: asks the application's, in terms of the streams the application knows. */
	private WebTransportSendBudget firstToSend (WebTransportSession session, List<WebTransportStream> ready,
		boolean datagramWaiting, int remaining) {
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
		if (chosen == null) return answer.holds() ? WebTransportSendBudget.hold() : null;
		if (!(chosen instanceof Stream) || chosen.connection() != this) return null;
		WebTransportStream stream = ((Stream)chosen).stream;
		if (stream == null) return null;
		WebTransportSendBudget result = answer.limit() > 0 ? WebTransportSendBudget.of(answer.limit(), stream)
			: WebTransportSendBudget.of(stream);
		return answer.holds() ? result.thenHold() : result;
	}

	/** The session's list of streams, seen as the application's: each stream's user object is its adapter. Not a copy. */
	private static final class ReadyStreams extends AbstractList<QuicStream> implements RandomAccess {
		List<WebTransportStream> ready;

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

	@Override
	public Object getUserObject () {
		return userObject;
	}

	@Override
	public void setUserObject (Object userObject) {
		this.userObject = userObject;
	}

	// --- WebTransportSessionListener ---

	@Override
	public WebTransportStreamListener onStreamOpened (WebTransportSession session, WebTransportStream stream) {
		if (listener == null || closeRequested) return null;
		Stream adapter = new Stream(null);
		adapter.stream = stream;
		stream.setUserObject(adapter);
		adapter.listener = listener.onStreamOpened(this, adapter);
		return adapter.listener == null ? null : adapter;
	}

	@Override
	public void onDatagram (WebTransportSession session, byte[] data, int offset, int length) {
		if (listener != null && !closeRequested) listener.onDatagram(this, data, offset, length);
	}

	@Override
	public void onClosed (WebTransportSession session, EngineCloseReason reason) {
		server.closed(this);
		if (listener != null) listener.onClosed(this, QuicConnectionAdapter.toCloseReason(reason));
	}

	private final class Stream implements QuicStream, WebTransportStreamListener, SendBudget.Holder {
		private final SendBudget sendBudget = new SendBudget();

		@Override
		public SendBudget sendBudget () {
			return sendBudget;
		}

		WebTransportStream stream;
		StreamListener listener;

		Stream (StreamListener listener) {
			this.listener = listener;
		}

		@Override
		public QuicConnection connection () {
			return WebTransportConnection.this;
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
			if (errorCode < 0) throw new IllegalArgumentException("errorCode must not be negative: " + errorCode);
			stream.reset(errorCode);
		}

		@Override
		public void stopReading (int errorCode) {
			if (errorCode < 0) throw new IllegalArgumentException("errorCode must not be negative: " + errorCode);
			stream.stopReading(errorCode);
		}

		@Override
		public void onData (WebTransportStream stream, byte[] data, int offset, int length) {
			if (listener != null) listener.onData(this, data, offset, length);
		}

		@Override
		public void onFinished (WebTransportStream stream) {
			if (listener != null) listener.onFinished(this);
		}

		@Override
		public void onReset (WebTransportStream stream, long errorCode) {
			if (listener != null) listener.onReset(this, QuicConnectionAdapter.toInt(errorCode));
		}

		@Override
		public void onStopped (WebTransportStream stream, long errorCode) {
			if (listener != null) listener.onStopped(this, QuicConnectionAdapter.toInt(errorCode));
		}
	}
}

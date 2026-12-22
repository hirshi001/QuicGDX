package com.hirshi001.quicgdx.web;

import java.util.ArrayList;
import java.util.HashMap;

import com.hirshi001.quicgdx.SendScheduler;
import com.hirshi001.quicgdx.CloseReason;
import com.hirshi001.quicgdx.ConnectOptions;
import com.hirshi001.quicgdx.ConnectionListener;
import com.hirshi001.quicgdx.Protocol;
import com.hirshi001.quicgdx.QuicClient;
import com.hirshi001.quicgdx.QuicConnection;
import com.hirshi001.quicgdx.QuicStream;
import com.hirshi001.quicgdx.StreamListener;

/**
 * The {@link QuicClient} for browsers, on the browser's own WebTransport. Subclasses exist for each way of running Java in a
 * browser, and supply only the means of reaching JavaScript.
 * <p>
 * The browser works in the background, but listeners are only called from inside {@link #update()}.
 * <p>
 * Some things are the browser's to decide and differ from other platforms:
 * {@link ConnectOptions#applicationProtocol} is ignored; a certificate is accepted by its hash only if it is valid for at
 * most two weeks; when a connection fails, the browser says little about why; and a browser may not pass on the code a
 * server gave for stopping a stream, in which case {@link StreamListener#onStopped} is given 0.
 */
public abstract class WebQuicClient implements QuicClient {
	private final ArrayList<Connection> connections = new ArrayList<>();
	private final ArrayList<Connection> updating = new ArrayList<>();
	private byte[] scratch = new byte[65536];
	private boolean disposed;

	/**
	 * Starts a connection, by calling the function made from {@link WebTransportScript#SCRIPT}.
	 *
	 * @param certificateHashes the hashes to accept, as hexadecimal separated by commas, or null
	 */
	protected abstract WebTransportBridge open (String url, String certificateHashes);

	@Override
	public QuicConnection connect (ConnectOptions options, ConnectionListener listener) {
		if (disposed) throw new IllegalStateException("The client has been disposed");
		if (options.host == null || options.host.isEmpty()) throw new IllegalArgumentException("options.host must be set");
		String host = options.host.indexOf(':') >= 0 && !options.host.startsWith("[") ? "[" + options.host + "]" : options.host;
		String path = options.path == null || options.path.isEmpty() ? "/" : options.path;
		if (!path.startsWith("/")) path = "/" + path;
		String hashes = null;
		if (options.serverCertificateHashes != null && options.serverCertificateHashes.length > 0) {
			StringBuilder hex = new StringBuilder();
			for (byte[] hash : options.serverCertificateHashes) {
				if (hash == null || hash.length != 32)
					throw new IllegalArgumentException("Each certificate hash must be a 32 byte SHA-256");
				if (hex.length() > 0) hex.append(',');
				for (byte b : hash) {
					hex.append(Character.forDigit((b >> 4) & 0xF, 16));
					hex.append(Character.forDigit(b & 0xF, 16));
				}
			}
			hashes = hex.toString();
		}
		Connection connection = new Connection(open("https://" + host + ":" + options.port + path, hashes), listener);
		connections.add(connection);
		return connection;
	}

	@Override
	public void update () {
		if (disposed) return;
		// Connections can close, and so leave the list, while it is being gone through.
		updating.clear();
		updating.addAll(connections);
		for (int i = 0; i < updating.size(); i++)
			updating.get(i).update();
		updating.clear();
	}

	/** Closes every connection, telling the servers and the listeners. */
	@Override
	public void dispose () {
		if (disposed) return;
		disposed = true;
		ArrayList<Connection> open = new ArrayList<>(connections);
		connections.clear();
		for (int i = 0; i < open.size(); i++) {
			Connection connection = open.get(i);
			connection.bridge.close(0, "");
			connection.ended(new CloseReason(CloseReason.Kind.APPLICATION, false, 0, ""));
		}
	}

	static int toInt (double code) {
		return code < 0 ? 0 : code > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int)code;
	}

	private final class Connection implements QuicConnection {
		final WebTransportBridge bridge;
		private final ConnectionListener listener;
		private final HashMap<Integer, Stream> streams = new HashMap<>();
		private Object userObject;
		private boolean connected, closed, closeRequested;

		Connection (WebTransportBridge bridge, ConnectionListener listener) {
			this.bridge = bridge;
			this.listener = listener;
		}

		/** Does nothing: a browser sends in an order of its own choosing. */
		@Override
		public void setSendScheduler (SendScheduler scheduler) {
		}

		void update () {
			while (!closed && bridge.next()) {
				int type = bridge.type();
				switch (type) {
				case WebTransportScript.CONNECTED:
					connected = true;
					if (listener != null) listener.onConnected(this);
					break;
				case WebTransportScript.CLOSED:
					ended(new CloseReason(CloseReason.Kind.APPLICATION, !closeRequested, toInt(bridge.code()), bridge.text()));
					break;
				case WebTransportScript.CONNECT_FAILED:
					ended(new CloseReason(CloseReason.Kind.CONNECT_FAILED, false, 0, bridge.text()));
					break;
				case WebTransportScript.FAILED:
					// A browser reports its own closing this way if the server answers by dropping the connection.
					ended(closeRequested ? new CloseReason(CloseReason.Kind.APPLICATION, false, 0, "")
						: new CloseReason(CloseReason.Kind.ERROR, true, 0, bridge.text()));
					break;
				case WebTransportScript.STREAM_OPENED: {
					Stream stream = new Stream(this, bridge.stream(), bridge.code() != 0, false);
					streams.put(stream.id, stream);
					stream.listener = listener == null || closeRequested ? null : listener.onStreamOpened(this, stream);
					if (stream.listener == null) {
						// Refused: read nothing, and send nothing back.
						stream.stopReading(0);
						stream.reset(0);
					}
					break;
				}
				case WebTransportScript.DATAGRAM:
					if (listener != null && !closeRequested) {
						int length = readData();
						listener.onDatagram(this, scratch, 0, length);
					}
					break;
				default: {
					Stream stream = streams.get(bridge.stream());
					if (stream != null) stream.event(type);
				}
				}
			}
		}

		byte[] scratch () {
			return scratch;
		}

		int readData () {
			int length = bridge.dataLength();
			if (scratch.length < length) scratch = new byte[length];
			bridge.data(scratch);
			return length;
		}

		void ended (CloseReason reason) {
			if (closed) return;
			closed = true;
			connected = false;
			connections.remove(this);
			streams.clear();
			if (listener != null) listener.onClosed(this, reason);
		}

		void forget (Stream stream) {
			if (streams.remove(stream.id) != null) bridge.forget(stream.id);
		}

		boolean isLive () {
			return !closed && !closeRequested;
		}

		@Override
		public Protocol protocol () {
			return Protocol.WEBTRANSPORT;
		}

		@Override
		public boolean isConnected () {
			return connected && isLive();
		}

		@Override
		public QuicStream openStream (boolean bidirectional, StreamListener listener) {
			if (!isLive()) throw new IllegalStateException("The connection is closed");
			Stream stream = new Stream(this, bridge.openStream(bidirectional), bidirectional, true);
			stream.listener = listener;
			streams.put(stream.id, stream);
			return stream;
		}

		@Override
		public boolean sendDatagram (byte[] data, int offset, int length) {
			if (offset < 0 || length < 0 || offset + length > data.length)
				throw new IndexOutOfBoundsException("offset " + offset + ", length " + length + ", array " + data.length);
			return isConnected() && bridge.sendDatagram(data, offset, length);
		}

		@Override
		public int maxDatagramSize () {
			return isConnected() ? bridge.maxDatagramSize() : 0;
		}

		@Override
		public void close (int errorCode, String reason) {
			if (errorCode < 0) throw new IllegalArgumentException("errorCode must not be negative: " + errorCode);
			if (!isLive()) return;
			// The listener hears of it from update(), once the browser has done it.
			closeRequested = true;
			bridge.close(errorCode, reason == null ? "" : reason);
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

	private static final class Stream implements QuicStream {
		private final Connection connection;
		final int id;
		private final boolean bidirectional, local;
		StreamListener listener;
		/** Each direction is over once it has been ended by either side, or for a one-way stream never existed. */
		private boolean readOver, writeOver;
		private boolean writeEnded, stoppedByPeer;

		Stream (Connection connection, int id, boolean bidirectional, boolean local) {
			this.connection = connection;
			this.id = id;
			this.bidirectional = bidirectional;
			this.local = local;
			if (!bidirectional) {
				if (local)
					readOver = true;
				else
					writeOver = true;
			}
		}

		void event (int type) {
			switch (type) {
			case WebTransportScript.STREAM_DATA:
				if (!readOver && listener != null) {
					int length = connection.readData();
					listener.onData(this, connection.scratch(), 0, length);
				}
				break;
			case WebTransportScript.STREAM_FINISHED:
			case WebTransportScript.STREAM_RESET: {
				if (readOver) break;
				StreamListener current = listener;
				int code = toInt(connection.bridge.code());
				readOver();
				if (current == null) break;
				if (type == WebTransportScript.STREAM_FINISHED)
					current.onFinished(this);
				else
					current.onReset(this, code);
				break;
			}
			case WebTransportScript.STREAM_STOPPED: {
				if (writeOver) break;
				StreamListener current = listener;
				int code = toInt(connection.bridge.code());
				stoppedByPeer = true;
				writeOver();
				if (current != null) current.onStopped(this, code);
				break;
			}
			default:
			}
		}

		private void readOver () {
			readOver = true;
			if (writeOver) connection.forget(this);
		}

		private void writeOver () {
			writeOver = true;
			if (readOver) connection.forget(this);
		}

		@Override
		public QuicConnection connection () {
			return connection;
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
		public void setListener (StreamListener listener) {
			this.listener = listener;
		}

		@Override
		public void write (byte[] data, int offset, int length) {
			if (offset < 0 || length < 0 || offset + length > data.length)
				throw new IndexOutOfBoundsException("offset " + offset + ", length " + length + ", array " + data.length);
			if (!local && !bidirectional) throw new IllegalStateException("The peer opened this stream as one-way");
			if (writeEnded) throw new IllegalStateException("The stream has been finished or reset");
			// Data for a stream the peer has stopped, or that has gone with its connection, has nowhere to go.
			if (stoppedByPeer || !connection.isLive() || length == 0) return;
			connection.bridge.write(id, data, offset, length);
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
			return writeOver || !connection.isLive() ? 0 : (long)connection.bridge.buffered(id);
		}

		@Override
		public void finish () {
			if (writeEnded || (!local && !bidirectional)) return;
			writeEnded = true;
			if (writeOver || !connection.isLive()) return;
			connection.bridge.finish(id);
			writeOver();
		}

		@Override
		public void reset (int errorCode) {
			if (errorCode < 0) throw new IllegalArgumentException("errorCode must not be negative: " + errorCode);
			if (writeEnded || (!local && !bidirectional)) return;
			writeEnded = true;
			if (writeOver || !connection.isLive()) return;
			connection.bridge.reset(id, errorCode);
			writeOver();
		}

		@Override
		public void stopReading (int errorCode) {
			if (errorCode < 0) throw new IllegalArgumentException("errorCode must not be negative: " + errorCode);
			if (readOver || !connection.isLive()) return;
			connection.bridge.stopReading(id, errorCode);
			readOver();
		}
	}
}

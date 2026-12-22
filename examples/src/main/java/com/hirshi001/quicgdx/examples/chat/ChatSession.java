package com.hirshi001.quicgdx.examples.chat;

import com.hirshi001.quicgdx.CloseReason;
import com.hirshi001.quicgdx.ConnectOptions;
import com.hirshi001.quicgdx.ConnectionListener;
import com.hirshi001.quicgdx.QuicClient;
import com.hirshi001.quicgdx.QuicConnection;
import com.hirshi001.quicgdx.QuicStream;

/**
 * A client's side of the chat. Nothing here knows what platform it is on: it is given a {@link QuicClient}, and that is the
 * only thing a desktop program and a web page make differently.
 * <p>
 * The owner calls {@link QuicClient#update()} regularly, from which everything here that reacts to the server is called.
 */
public final class ChatSession implements ConnectionListener {
	/** Where lines for the person chatting are shown. */
	public interface Output {
		void show (String line);
	}

	private final Output output;
	private final QuicConnection connection;
	private final QuicStream stream;
	private boolean closed;

	/**
	 * @param certificateHash the SHA-256 hash of the server's certificate, for a server with a self-signed one, or null for a
	 *           server with a certificate that a certificate authority issued
	 */
	public ChatSession (QuicClient client, String host, int port, byte[] certificateHash, String name, Output output) {
		this.output = output;
		ConnectOptions options = new ConnectOptions(host, port);
		if (certificateHash != null) options.serverCertificateHashes = new byte[][] {certificateHash};
		output.show("connecting to " + host + ":" + port + "...");
		connection = client.connect(options, this);

		// There is no need to wait to be connected: what is written now is sent as soon as it can be.
		stream = connection.openStream(true, new Messages.Reader() {
			@Override
			protected void onMessage (QuicStream from, String text) {
				output.show(text);
			}
		});
		Messages.send(stream, name);
	}

	/** Acts on a line the person typed. */
	public void say (String line) {
		if (closed || line.isEmpty()) return;
		if (line.equals("/quit")) {
			connection.close(0, "quit");
		} else if (line.equals("/ping")) {
			// A datagram: quick, and no great loss if it never arrives. The server sends it straight back.
			long now = System.currentTimeMillis();
			byte[] time = new byte[8];
			for (int i = 0; i < 8; i++)
				time[i] = (byte)(now >>> (56 - 8 * i));
			if (!connection.sendDatagram(time, 0, 8)) output.show("(not connected yet)");
		} else {
			Messages.send(stream, line);
		}
	}

	public boolean isClosed () {
		return closed;
	}

	@Override
	public void onConnected (QuicConnection connection) {
		output.show("connected over " + connection.protocol() + ". /ping and /quit are commands.");
	}

	@Override
	public void onDatagram (QuicConnection connection, byte[] data, int offset, int length) {
		if (length != 8) return;
		long sent = 0;
		for (int i = 0; i < 8; i++)
			sent = (sent << 8) | (data[offset + i] & 0xFF);
		output.show("pong: " + (System.currentTimeMillis() - sent) + " ms there and back");
	}

	@Override
	public void onClosed (QuicConnection connection, CloseReason reason) {
		closed = true;
		output.show("disconnected: " + reason);
	}
}

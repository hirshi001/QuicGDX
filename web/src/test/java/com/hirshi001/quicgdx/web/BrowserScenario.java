package com.hirshi001.quicgdx.web;

import java.util.ArrayList;
import java.util.List;

import com.hirshi001.quicgdx.CloseReason;
import com.hirshi001.quicgdx.ConnectOptions;
import com.hirshi001.quicgdx.ConnectionListener;
import com.hirshi001.quicgdx.Protocol;
import com.hirshi001.quicgdx.QuicClient;
import com.hirshi001.quicgdx.QuicConnection;
import com.hirshi001.quicgdx.QuicStream;
import com.hirshi001.quicgdx.StreamListener;

/**
 * Puts a browser client through its paces against the server in the server module's tests, using nothing but the game-facing
 * API. It is compiled into a page by each of the browser modules, and written to suit all of their compilers.
 * <p>
 * Call {@link #tick()} every few milliseconds until it returns true. Each step reports a line starting PASS or FAIL.
 */
public final class BrowserScenario {
	public interface Reporter {
		void log (String line);
	}

	/** What arrives on one stream. */
	private static final class Received implements StreamListener {
		final StringBuilder text = new StringBuilder();
		int length;
		boolean intact = true;
		boolean finished;
		int resetCode = -1, stoppedCode = -1;

		@Override
		public void onData (QuicStream stream, byte[] data, int offset, int length) {
			for (int i = 0; i < length; i++) {
				if (text.length() < 64) text.append((char)(data[offset + i] & 0xFF));
				if (data[offset + i] != pattern(this.length + i)) intact = false;
			}
			this.length += length;
		}

		@Override
		public void onFinished (QuicStream stream) {
			finished = true;
		}

		@Override
		public void onReset (QuicStream stream, int errorCode) {
			resetCode = errorCode;
		}

		@Override
		public void onStopped (QuicStream stream, int errorCode) {
			stoppedCode = errorCode;
		}
	}

	/** What one connection is told. */
	private static final class Side implements ConnectionListener {
		boolean connected;
		CloseReason closed;
		final List<Received> streams = new ArrayList<Received>();
		final List<String> datagrams = new ArrayList<String>();

		@Override
		public void onConnected (QuicConnection connection) {
			connected = true;
		}

		@Override
		public StreamListener onStreamOpened (QuicConnection connection, QuicStream stream) {
			Received received = new Received();
			streams.add(received);
			return received;
		}

		@Override
		public void onDatagram (QuicConnection connection, byte[] data, int offset, int length) {
			datagrams.add(text(data, offset, length));
		}

		@Override
		public void onClosed (QuicConnection connection, CloseReason reason) {
			closed = reason;
		}
	}

	private abstract static class Step {
		final String name;

		Step (String name) {
			this.name = name;
		}

		abstract void start ();

		/** Returns null while there is nothing to say yet, an empty string on success, or what went wrong. */
		abstract String check ();
	}

	private static final int TICKS_PER_STEP = 1500;

	private final QuicClient client;
	private final String host;
	private final int port;
	private final byte[] certificateHash;
	private final Reporter reporter;
	private final List<Step> steps = new ArrayList<Step>();
	private int stepIndex = -1, ticks;
	private boolean finished;

	private final Side main = new Side(), second = new Side(), third = new Side();
	private QuicConnection connection, secondConnection;
	private Received echo, big, abandoned;

	public BrowserScenario (QuicClient client, String host, int port, String certificateHashHex, Reporter reporter) {
		this.client = client;
		this.host = host;
		this.port = port;
		this.reporter = reporter;
		certificateHash = new byte[certificateHashHex.length() / 2];
		for (int i = 0; i < certificateHash.length; i++)
			certificateHash[i] = (byte)Integer.parseInt(certificateHashHex.substring(i * 2, i * 2 + 2), 16);
		addSteps();
	}

	static byte pattern (int index) {
		return (byte)(index * 31 + (index >> 8));
	}

	static String text (byte[] data, int offset, int length) {
		StringBuilder text = new StringBuilder();
		for (int i = 0; i < length; i++)
			text.append((char)(data[offset + i] & 0xFF));
		return text.toString();
	}

	static byte[] bytes (String text) {
		byte[] data = new byte[text.length()];
		for (int i = 0; i < data.length; i++)
			data[i] = (byte)text.charAt(i);
		return data;
	}

	private ConnectOptions options (byte[] hash) {
		ConnectOptions options = new ConnectOptions(host, port);
		options.path = "/scenario";
		options.serverCertificateHashes = new byte[][] {hash};
		return options;
	}

	private static String describe (CloseReason reason) {
		return reason.kind + (reason.byPeer ? " by peer" : "") + ", code " + reason.errorCode + ", \"" + reason.message + "\"";
	}

	private void addSteps () {
		steps.add(new Step("connects") {
			void start () {
				connection = client.connect(options(certificateHash), main);
				if (connection.isConnected()) throw new IllegalStateException("connected before it could be");
			}

			String check () {
				if (main.closed != null) return "closed: " + describe(main.closed);
				if (!main.connected) return null;
				if (!connection.isConnected()) return "isConnected() is false";
				return connection.protocol() == Protocol.WEBTRANSPORT ? "" : "protocol is " + connection.protocol();
			}
		});
		steps.add(new Step("stream opened by the server arrives") {
			void start () {
			}

			String check () {
				if (main.streams.isEmpty() || !main.streams.get(0).finished) return null;
				String text = main.streams.get(0).text.toString();
				return text.equals("welcome") ? "" : "got \"" + text + "\"";
			}
		});
		steps.add(new Step("two-way stream echoes") {
			void start () {
				echo = new Received();
				QuicStream stream = connection.openStream(true, echo);
				stream.write(bytes("hello from the game"), 0, 19);
				stream.finish();
				if (!stream.isLocal() || !stream.isBidirectional()) throw new IllegalStateException("wrong kind of stream");
			}

			String check () {
				if (!echo.finished) return null;
				return echo.text.toString().equals("hello from the game") ? "" : "got \"" + echo.text + "\"";
			}
		});
		steps.add(new Step("datagram echoes") {
			void start () {
				if (connection.maxDatagramSize() < 1000) throw new IllegalStateException("max size " + connection.maxDatagramSize());
				if (!connection.sendDatagram(bytes("xdatagramx"), 1, 8)) throw new IllegalStateException("not sent");
				if (connection.sendDatagram(new byte[connection.maxDatagramSize() + 1], 0, connection.maxDatagramSize() + 1))
					throw new IllegalStateException("a datagram that is too long was taken");
			}

			String check () {
				if (main.datagrams.isEmpty()) return null;
				return main.datagrams.get(0).equals("datagram") ? "" : "got \"" + main.datagrams.get(0) + "\"";
			}
		});
		steps.add(new Step("one-way stream to the server arrives") {
			void start () {
				QuicStream stream = connection.openStream(false, null);
				stream.write(new byte[12345], 0, 12345);
				stream.finish();
			}

			String check () {
				if (main.datagrams.size() < 2) return null;
				return main.datagrams.get(1).equals("uni:12345") ? "" : "got \"" + main.datagrams.get(1) + "\"";
			}
		});
		steps.add(new Step("a megabyte echoes intact") {
			void start () {
				byte[] payload = new byte[1024 * 1024];
				for (int i = 0; i < payload.length; i++)
					payload[i] = pattern(i);
				big = new Received();
				QuicStream stream = connection.openStream(true, big);
				// In pieces, from one array that is reused, as a game would.
				byte[] piece = new byte[10000];
				for (int at = 0; at < payload.length; at += piece.length) {
					int length = Math.min(piece.length, payload.length - at);
					System.arraycopy(payload, at, piece, 0, length);
					stream.write(piece, 0, length);
				}
				if (stream.bufferedBytes() <= 0) throw new IllegalStateException("nothing is buffered");
				stream.finish();
			}

			String check () {
				if (!big.finished) return null;
				if (big.length != 1024 * 1024) return "got " + big.length + " bytes";
				return big.intact ? "" : "the bytes differ";
			}
		});
		steps.add(new Step("reset and stop codes from the server arrive") {
			void start () {
				abandoned = new Received();
				connection.openStream(true, abandoned).write(bytes("reset me"), 0, 8);
			}

			String check () {
				if (abandoned.resetCode < 0 || abandoned.stoppedCode < 0) return null;
				// Chrome says that the server stopped reading, but not the code it gave, which then arrives as 0.
				return abandoned.resetCode == 77 && (abandoned.stoppedCode == 78 || abandoned.stoppedCode == 0) ? ""
					: "reset " + abandoned.resetCode + ", stopped " + abandoned.stoppedCode;
			}
		});
		steps.add(new Step("a stream the game abandons does no harm") {
			void start () {
				QuicStream stream = connection.openStream(true, new Received());
				stream.write(bytes("never mind"), 0, 10);
				stream.reset(5);
				stream.stopReading(6);
				connection.sendDatagram(bytes("still here"), 0, 10);
			}

			String check () {
				if (main.datagrams.size() < 3) return null;
				return main.datagrams.get(2).equals("still here") ? "" : "got \"" + main.datagrams.get(2) + "\"";
			}
		});
		steps.add(new Step("server closes with a code and reason") {
			void start () {
				connection.openStream(true, null).write(bytes("close me"), 0, 8);
			}

			String check () {
				if (main.closed == null) return null;
				CloseReason reason = main.closed;
				boolean right = reason.kind == CloseReason.Kind.APPLICATION && reason.byPeer && reason.errorCode == 42
					&& reason.message.equals("bye from server") && !connection.isConnected();
				return right ? "" : describe(reason);
			}
		});
		steps.add(new Step("the game closes a second connection") {
			private boolean closing;

			void start () {
				secondConnection = client.connect(options(certificateHash), second);
			}

			String check () {
				if (second.connected && !closing) {
					closing = true;
					secondConnection.close(7, "bye from the game");
					if (secondConnection.isConnected()) return "still connected after close()";
					if (second.closed != null) return "the listener was told from inside close()";
				}
				if (second.closed == null) return null;
				CloseReason reason = second.closed;
				return closing && reason.kind == CloseReason.Kind.APPLICATION && !reason.byPeer ? "" : describe(reason);
			}
		});
		steps.add(new Step("a certificate with the wrong hash is refused") {
			void start () {
				client.connect(options(new byte[32]), third);
			}

			String check () {
				if (third.closed == null) return third.connected ? "connected" : null;
				return third.closed.kind == CloseReason.Kind.CONNECT_FAILED ? "" : describe(third.closed);
			}
		});
	}

	/** Returns true once every step has been tried. */
	public boolean tick () {
		if (finished) return true;
		try {
			client.update();
			if (stepIndex < 0) {
				stepIndex = 0;
				steps.get(0).start();
			}
			Step step = steps.get(stepIndex);
			String result = step.check();
			if (result == null && ++ticks < TICKS_PER_STEP) return false;
			if (result == null) result = "timed out";
			reporter.log(result.isEmpty() ? "PASS " + step.name : "FAIL " + step.name + ": " + result);
			// Without a connection, nothing after the first step means anything.
			if (!result.isEmpty() && stepIndex == 0) stepIndex = steps.size();
		} catch (RuntimeException ex) {
			reporter.log("FAIL " + steps.get(Math.max(stepIndex, 0)).name + ": threw " + ex);
		}
		ticks = 0;
		stepIndex++;
		while (stepIndex < steps.size()) {
			try {
				steps.get(stepIndex).start();
				return false;
			} catch (RuntimeException ex) {
				reporter.log("FAIL " + steps.get(stepIndex).name + ": threw " + ex);
				stepIndex++;
			}
		}
		finished = true;
		reporter.log("DONE");
		return true;
	}
}

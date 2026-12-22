package com.hirshi001.quicgdx.examples.chat;

import java.nio.charset.StandardCharsets;

import com.hirshi001.quicgdx.QuicStream;
import com.hirshi001.quicgdx.StreamListener;

/**
 * Sends and receives whole messages over a stream. A stream carries bytes with no boundaries between them: what was written
 * in one piece may arrive in several, or joined to the next. So each message is sent as its length, in four bytes, then its
 * text as UTF-8, and the receiver collects bytes until a whole message is there.
 */
public final class Messages {
	private Messages () {
	}

	/** Longer than anything said in a chat. A peer that claims to be sending more is up to no good. */
	static final int MAX_LENGTH = 16 * 1024;

	public static void send (QuicStream stream, String text) {
		byte[] body = text.getBytes(StandardCharsets.UTF_8);
		byte[] message = new byte[4 + body.length];
		message[0] = (byte)(body.length >>> 24);
		message[1] = (byte)(body.length >>> 16);
		message[2] = (byte)(body.length >>> 8);
		message[3] = (byte)body.length;
		System.arraycopy(body, 0, message, 4, body.length);
		stream.write(message, 0, message.length);
	}

	/** A stream's listener that hands over each message as it is completed. */
	public abstract static class Reader implements StreamListener {
		private byte[] pending = new byte[256];
		private int size;

		protected abstract void onMessage (QuicStream stream, String text);

		@Override
		public void onData (QuicStream stream, byte[] data, int offset, int length) {
			// The array given here is reused by the library, so what is not yet a whole message is copied.
			if (pending.length < size + length) {
				byte[] larger = new byte[Math.max(size + length, pending.length * 2)];
				System.arraycopy(pending, 0, larger, 0, size);
				pending = larger;
			}
			System.arraycopy(data, offset, pending, size, length);
			size += length;

			int at = 0;
			while (size - at >= 4) {
				int bodyLength = ((pending[at] & 0xFF) << 24) | ((pending[at + 1] & 0xFF) << 16) | ((pending[at + 2] & 0xFF) << 8)
					| (pending[at + 3] & 0xFF);
				if (bodyLength < 0 || bodyLength > MAX_LENGTH) {
					stream.stopReading(1);
					stream.reset(1);
					size = 0;
					return;
				}
				if (size - at < 4 + bodyLength) break;
				String text = new String(pending, at + 4, bodyLength, StandardCharsets.UTF_8);
				at += 4 + bodyLength;
				onMessage(stream, text);
			}
			System.arraycopy(pending, at, pending, 0, size - at);
			size -= at;
		}
	}

	/** Writes bytes as hexadecimal, which is how a certificate's hash is passed around by hand. */
	public static String toHex (byte[] bytes) {
		StringBuilder hex = new StringBuilder();
		for (byte b : bytes)
			hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
		return hex.toString();
	}

	public static byte[] fromHex (String hex) {
		byte[] bytes = new byte[hex.length() / 2];
		for (int i = 0; i < bytes.length; i++)
			bytes[i] = (byte)Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
		return bytes;
	}
}

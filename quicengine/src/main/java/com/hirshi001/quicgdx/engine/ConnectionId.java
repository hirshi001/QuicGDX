package com.hirshi001.quicgdx.engine;

import java.nio.ByteBuffer;

import com.hirshi001.quicgdx.ngtcp2.Ngtcp2;

/** A QUIC Connection ID, as a key for finding the connection a packet belongs to. */
final class ConnectionId {
	private final byte[] bytes = new byte[Ngtcp2.MAX_CIDLEN];
	private int length;
	private int hash;

	ConnectionId () {
	}

	ConnectionId (byte[] source) {
		length = Math.min(source.length, bytes.length);
		System.arraycopy(source, 0, bytes, 0, length);
		rehash();
	}

	/** Makes this the Connection ID at {@code offset} in a packet. Lets one instance be reused for every lookup. */
	void set (ByteBuffer packet, int offset, int length) {
		this.length = Math.min(length, bytes.length);
		for (int i = 0; i < this.length; i++)
			bytes[i] = packet.get(offset + i);
		rehash();
	}

	ConnectionId copy () {
		ConnectionId copy = new ConnectionId();
		copy.length = length;
		System.arraycopy(bytes, 0, copy.bytes, 0, length);
		copy.hash = hash;
		return copy;
	}

	private void rehash () {
		int h = length;
		for (int i = 0; i < length; i++)
			h = 31 * h + bytes[i];
		hash = h;
	}

	@Override
	public int hashCode () {
		return hash;
	}

	@Override
	public boolean equals (Object obj) {
		if (!(obj instanceof ConnectionId)) return false;
		ConnectionId other = (ConnectionId)obj;
		if (other.length != length) return false;
		for (int i = 0; i < length; i++)
			if (other.bytes[i] != bytes[i]) return false;
		return true;
	}
}

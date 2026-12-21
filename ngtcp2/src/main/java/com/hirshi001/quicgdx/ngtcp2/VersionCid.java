package com.hirshi001.quicgdx.ngtcp2;

import java.util.Arrays;

/**
 * The QUIC version and connection IDs read from a packet header by
 * {@link Ngtcp2#decodeVersionCid(VersionCid, byte[], int, int)}. The connection IDs are described as offsets into the packet
 * that was decoded, so decoding a packet allocates nothing. An instance can be reused for any number of packets.
 */
public final class VersionCid {
	/** Filled in by native code: version, dcid offset, dcid length, scid offset, scid length. */
	final int[] raw = new int[5];

	/** The QUIC version, or 0 for a short header packet or a Version Negotiation packet. */
	public int version () {
		return raw[0];
	}

	/** Offset of the Destination Connection ID within the decoded packet. */
	public int dcidOffset () {
		return raw[1];
	}

	public int dcidLength () {
		return raw[2];
	}

	/** Offset of the Source Connection ID within the decoded packet. Meaningless when {@link #scidLength()} is 0. */
	public int scidOffset () {
		return raw[3];
	}

	/** Length of the Source Connection ID. Always 0 for a short header packet, which carries none. */
	public int scidLength () {
		return raw[4];
	}

	/** Copies the Destination Connection ID out of {@code packet}, which must be the packet this was decoded from. */
	public byte[] dcid (byte[] packet) {
		return Arrays.copyOfRange(packet, dcidOffset(), dcidOffset() + dcidLength());
	}

	/** Copies the Source Connection ID out of {@code packet}, which must be the packet this was decoded from. */
	public byte[] scid (byte[] packet) {
		return Arrays.copyOfRange(packet, scidOffset(), scidOffset() + scidLength());
	}
}

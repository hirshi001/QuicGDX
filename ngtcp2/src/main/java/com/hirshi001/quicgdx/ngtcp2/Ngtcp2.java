package com.hirshi001.quicgdx.ngtcp2;

import java.nio.ByteBuffer;

/**
 * Static bindings to ngtcp2. The native library is loaded when this class is first used.
 * <p>
 * Methods that mirror an ngtcp2 function returning an error code return that code unchanged: 0 or a positive value on success
 * and a negative {@code ERR_*} value on failure. Invalid Java arguments, which would crash the C code, throw instead.
 */
public final class Ngtcp2 {
	/** QUIC version 1 (RFC 9000). */
	public static final int PROTO_VER_V1 = 0x00000001;
	/** QUIC version 2 (RFC 9369). */
	public static final int PROTO_VER_V2 = 0x6B3343CF;

	/** The longest Connection ID that QUIC v1 and v2 allow, in bytes. */
	public static final int MAX_CIDLEN = 20;

	public static final int ERR_INVALID_ARGUMENT = -201;
	public static final int ERR_NOBUF = -202;
	/** The peer does not yet allow another stream to be opened. */
	public static final int ERR_STREAM_ID_BLOCKED = -206;
	public static final int ERR_STREAM_SHUT_WR = -219;
	public static final int ERR_STREAM_NOT_FOUND = -220;
	/** The peer has closed the connection. */
	public static final int ERR_DRAINING = -224;
	/** The connection should be discarded without telling the peer. */
	public static final int ERR_DROP_CONN = -232;
	/** The packet has a QUIC version this library does not support; reply with a Version Negotiation packet. */
	public static final int ERR_VERSION_NEGOTIATION = -235;
	public static final int ERR_HANDSHAKE_TIMEOUT = -236;
	/** Nothing was heard from the peer for longer than the idle timeout. */
	public static final int ERR_IDLE_CLOSE = -238;
	/** Error codes below this value are fatal to the connection. */
	public static final int ERR_FATAL = -500;
	public static final int ERR_NOMEM = -501;
	public static final int ERR_CALLBACK_FAILURE = -502;

	static {
		NativeLibrary.load();
	}

	private Ngtcp2 () {
	}

	// @off
	/*JNI
	#include <ngtcp2/ngtcp2.h>
	*/

	/** The version of the bundled ngtcp2 library, such as {@code "1.27.0"}. */
	public static native String version (); /*
		return env->NewStringUTF(ngtcp2_version(0)->version_str);
	*/

	/** The version of the bundled ngtcp2 library as a number: {@code 0x010203} for 1.2.3. */
	public static native int versionNumber (); /*
		return ngtcp2_version(0)->version_num;
	*/

	/** A human readable description of an {@code ERR_*} code. */
	public static native String strerror (int error); /*
		return env->NewStringUTF(ngtcp2_strerror(error));
	*/

	/** Whether an {@code ERR_*} code means the connection can no longer be used. */
	public static native boolean isFatalError (int error); /*
		return ngtcp2_err_is_fatal(error) != 0;
	*/

	/** Whether this library can speak the given QUIC version. */
	public static native boolean isSupportedVersion (int version); /*
		return ngtcp2_is_supported_version((uint32_t)version) != 0;
	*/

	/** Whether the given QUIC version is one reserved for exercising version negotiation. */
	public static native boolean isReservedVersion (int version); /*
		return ngtcp2_is_reserved_version((uint32_t)version) != 0;
	*/

	/**
	 * Reads the QUIC version and connection IDs from the first {@code length} bytes of {@code packet}. This is the first thing
	 * to do with a received datagram, to find the connection it belongs to.
	 *
	 * @param shortDcidLength the length of the Destination Connection IDs this endpoint issues, at most {@link #MAX_CIDLEN}.
	 *           Short header packets do not carry the length, so it must be supplied. Ignored for long header packets.
	 * @return 0 on success. {@link #ERR_VERSION_NEGOTIATION} if the version is unsupported, in which case {@code dest} is
	 *         still filled in. {@link #ERR_INVALID_ARGUMENT} if the header could not be decoded.
	 */
	public static int decodeVersionCid (VersionCid dest, byte[] packet, int length, int shortDcidLength) {
		if (length < 0 || length > packet.length) throw new IllegalArgumentException("length out of range: " + length);
		if (shortDcidLength < 0 || shortDcidLength > MAX_CIDLEN)
			throw new IllegalArgumentException("shortDcidLength out of range: " + shortDcidLength);
		return decodeVersionCid(packet, length, shortDcidLength, dest.raw);
	}

	private static native int decodeVersionCid (byte[] packet, int length, int shortDcidLength, int[] out); /*
		const uint8_t* data = (const uint8_t*)packet;
		ngtcp2_version_cid vc;
		int rv = ngtcp2_pkt_decode_version_cid(&vc, data, (size_t)length, (size_t)shortDcidLength);
		if (rv == 0 || rv == NGTCP2_ERR_VERSION_NEGOTIATION) {
			out[0] = (jint)vc.version;
			out[1] = (jint)(vc.dcid - data);
			out[2] = (jint)vc.dcidlen;
			out[3] = vc.scid ? (jint)(vc.scid - data) : 0;
			out[4] = (jint)vc.scidlen;
		}
		return rv;
	*/

	/**
	 * As {@link #decodeVersionCid(VersionCid, byte[], int, int)}, for a packet of {@code length} bytes starting at
	 * {@code offset} in a direct buffer. The offsets in {@code dest} are relative to {@code offset}.
	 */
	public static int decodeVersionCid (VersionCid dest, ByteBuffer packet, int offset, int length, int shortDcidLength) {
		if (!packet.isDirect()) throw new IllegalArgumentException("packet must be a direct buffer");
		if (offset < 0 || length < 0 || offset + length > packet.capacity())
			throw new IllegalArgumentException("offset and length out of range: " + offset + ", " + length);
		if (shortDcidLength < 0 || shortDcidLength > MAX_CIDLEN)
			throw new IllegalArgumentException("shortDcidLength out of range: " + shortDcidLength);
		return decodeVersionCidDirect(packet, offset, length, shortDcidLength, dest.raw);
	}

	private static native int decodeVersionCidDirect (ByteBuffer packet, int offset, int length, int shortDcidLength,
		int[] out); /*
		const uint8_t* data = (const uint8_t*)packet + offset;
		ngtcp2_version_cid vc;
		int rv = ngtcp2_pkt_decode_version_cid(&vc, data, (size_t)length, (size_t)shortDcidLength);
		if (rv == 0 || rv == NGTCP2_ERR_VERSION_NEGOTIATION) {
			out[0] = (jint)vc.version;
			out[1] = (jint)(vc.dcid - data);
			out[2] = (jint)vc.dcidlen;
			out[3] = vc.scid ? (jint)(vc.scid - data) : 0;
			out[4] = (jint)vc.scidlen;
		}
		return rv;
	*/

	/**
	 * Writes a Version Negotiation packet into {@code dest}.
	 *
	 * @param unusedRandom a random value; only its low 7 bits are used
	 * @param dcid the Source Connection ID of the client packet being answered
	 * @param scid the Destination Connection ID of the client packet being answered
	 * @param versions the QUIC versions to offer
	 * @return the number of bytes written, or {@link #ERR_NOBUF} if {@code dest} is too small
	 */
	public static int writeVersionNegotiation (byte[] dest, int unusedRandom, byte[] dcid, byte[] scid, int[] versions) {
		// The lengths are each encoded in a single byte.
		if (dcid.length > 255) throw new IllegalArgumentException("dcid too long: " + dcid.length);
		if (scid.length > 255) throw new IllegalArgumentException("scid too long: " + scid.length);
		return writeVersionNegotiation(dest, dest.length, (byte)unusedRandom, dcid, dcid.length, scid, scid.length, versions,
			versions.length);
	}

	private static native int writeVersionNegotiation (byte[] dest, int destLength, byte unusedRandom, byte[] dcid,
		int dcidLength, byte[] scid, int scidLength, int[] versions, int versionCount); /*
		return (jint)ngtcp2_pkt_write_version_negotiation((uint8_t*)dest, (size_t)destLength, (uint8_t)unusedRandom,
			(const uint8_t*)dcid, (size_t)dcidLength, (const uint8_t*)scid, (size_t)scidLength, (const uint32_t*)versions,
			(size_t)versionCount);
	*/
}

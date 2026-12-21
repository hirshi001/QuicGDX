package com.hirshi001.quicgdx.ngtcp2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class Ngtcp2Test {
	private static final byte[] DCID = {1, 2, 3, 4, 5, 6, 7, 8};
	private static final byte[] SCID = {9, 10, 11, 12};

	/** A long header packet: flags, version, DCID, SCID, then zero padding up to {@code size}. */
	private static byte[] longHeaderPacket (int version, byte[] dcid, byte[] scid, int size) {
		byte[] packet = new byte[size];
		int i = 0;
		packet[i++] = (byte)0xC0;
		packet[i++] = (byte)(version >>> 24);
		packet[i++] = (byte)(version >>> 16);
		packet[i++] = (byte)(version >>> 8);
		packet[i++] = (byte)version;
		packet[i++] = (byte)dcid.length;
		System.arraycopy(dcid, 0, packet, i, dcid.length);
		i += dcid.length;
		packet[i++] = (byte)scid.length;
		System.arraycopy(scid, 0, packet, i, scid.length);
		return packet;
	}

	@Test
	void loadsTheBundledLibraryVersion () {
		String expected = System.getProperty("quicgdx.ngtcp2.version");
		assertEquals(expected, Ngtcp2.version());

		String[] parts = expected.split("\\.");
		int number = Integer.parseInt(parts[0]) << 16 | Integer.parseInt(parts[1]) << 8 | Integer.parseInt(parts[2]);
		assertEquals(number, Ngtcp2.versionNumber());
	}

	@Test
	void describesErrors () {
		assertEquals("ERR_INVALID_ARGUMENT", Ngtcp2.strerror(Ngtcp2.ERR_INVALID_ARGUMENT));
		assertEquals("ERR_NOBUF", Ngtcp2.strerror(Ngtcp2.ERR_NOBUF));
		assertEquals("ERR_VERSION_NEGOTIATION", Ngtcp2.strerror(Ngtcp2.ERR_VERSION_NEGOTIATION));
		assertEquals("ERR_NOMEM", Ngtcp2.strerror(Ngtcp2.ERR_NOMEM));
		assertEquals("ERR_CALLBACK_FAILURE", Ngtcp2.strerror(Ngtcp2.ERR_CALLBACK_FAILURE));
	}

	@Test
	void classifiesFatalErrors () {
		assertFalse(Ngtcp2.isFatalError(Ngtcp2.ERR_INVALID_ARGUMENT));
		assertFalse(Ngtcp2.isFatalError(Ngtcp2.ERR_VERSION_NEGOTIATION));
		assertTrue(Ngtcp2.isFatalError(Ngtcp2.ERR_NOMEM));
		assertTrue(Ngtcp2.isFatalError(Ngtcp2.ERR_CALLBACK_FAILURE));
	}

	@Test
	void recognisesQuicVersions () {
		assertTrue(Ngtcp2.isSupportedVersion(Ngtcp2.PROTO_VER_V1));
		assertTrue(Ngtcp2.isSupportedVersion(Ngtcp2.PROTO_VER_V2));
		assertFalse(Ngtcp2.isSupportedVersion(0x0A0A0A0A));
		assertFalse(Ngtcp2.isSupportedVersion(0xFF00001D));

		assertTrue(Ngtcp2.isReservedVersion(0x0A0A0A0A));
		assertTrue(Ngtcp2.isReservedVersion(0xFAFAFAFA));
		assertFalse(Ngtcp2.isReservedVersion(Ngtcp2.PROTO_VER_V1));
	}

	@Test
	void decodesLongHeader () {
		byte[] packet = longHeaderPacket(Ngtcp2.PROTO_VER_V1, DCID, SCID, 1200);
		VersionCid vc = new VersionCid();

		assertEquals(0, Ngtcp2.decodeVersionCid(vc, packet, packet.length, 0));
		assertEquals(Ngtcp2.PROTO_VER_V1, vc.version());
		assertEquals(6, vc.dcidOffset());
		assertArrayEquals(DCID, vc.dcid(packet));
		assertArrayEquals(SCID, vc.scid(packet));
	}

	@Test
	void decodesVersionsAboveTheSignedIntRange () {
		byte[] packet = longHeaderPacket(Ngtcp2.PROTO_VER_V2, DCID, SCID, 1200);
		VersionCid vc = new VersionCid();

		assertEquals(0, Ngtcp2.decodeVersionCid(vc, packet, packet.length, 0));
		assertEquals(Ngtcp2.PROTO_VER_V2, vc.version());
	}

	@Test
	void decodesShortHeader () {
		byte[] packet = new byte[32];
		packet[0] = 0x40;
		System.arraycopy(DCID, 0, packet, 1, DCID.length);
		VersionCid vc = new VersionCid();

		assertEquals(0, Ngtcp2.decodeVersionCid(vc, packet, packet.length, DCID.length));
		assertEquals(0, vc.version());
		assertArrayEquals(DCID, vc.dcid(packet));
		assertEquals(0, vc.scidLength());
	}

	@Test
	void asksForVersionNegotiationOnUnknownVersion () {
		byte[] packet = longHeaderPacket(0x0A0A0A0A, DCID, SCID, 1200);
		VersionCid vc = new VersionCid();

		assertEquals(Ngtcp2.ERR_VERSION_NEGOTIATION, Ngtcp2.decodeVersionCid(vc, packet, packet.length, 0));
		assertEquals(0x0A0A0A0A, vc.version());
		assertArrayEquals(DCID, vc.dcid(packet));
		assertArrayEquals(SCID, vc.scid(packet));
	}

	@Test
	void rejectsTruncatedPackets () {
		byte[] packet = longHeaderPacket(Ngtcp2.PROTO_VER_V1, DCID, SCID, 1200);
		VersionCid vc = new VersionCid();

		assertEquals(Ngtcp2.ERR_INVALID_ARGUMENT, Ngtcp2.decodeVersionCid(vc, packet, 0, 0));
		assertEquals(Ngtcp2.ERR_INVALID_ARGUMENT, Ngtcp2.decodeVersionCid(vc, packet, 6 + DCID.length, 0));
	}

	@Test
	void validatesArgumentsBeforeCallingNativeCode () {
		byte[] packet = new byte[32];
		VersionCid vc = new VersionCid();

		assertThrows(IllegalArgumentException.class, () -> Ngtcp2.decodeVersionCid(vc, packet, packet.length + 1, 0));
		assertThrows(IllegalArgumentException.class, () -> Ngtcp2.decodeVersionCid(vc, packet, -1, 0));
		assertThrows(IllegalArgumentException.class,
			() -> Ngtcp2.decodeVersionCid(vc, packet, packet.length, Ngtcp2.MAX_CIDLEN + 1));
	}

	@Test
	void writesVersionNegotiationThatDecodesBack () {
		byte[] packet = new byte[256];
		int[] versions = {Ngtcp2.PROTO_VER_V1, Ngtcp2.PROTO_VER_V2};

		int length = Ngtcp2.writeVersionNegotiation(packet, 0x55, DCID, SCID, versions);
		// Flags, version 0, two length-prefixed connection IDs, then 4 bytes per offered version.
		assertEquals(1 + 4 + 1 + DCID.length + 1 + SCID.length + 4 * versions.length, length);

		VersionCid vc = new VersionCid();
		assertEquals(0, Ngtcp2.decodeVersionCid(vc, packet, length, 0));
		assertEquals(0, vc.version());
		assertArrayEquals(DCID, vc.dcid(packet));
		assertArrayEquals(SCID, vc.scid(packet));

		int offered = length - 4 * versions.length;
		assertArrayEquals(new byte[] {0, 0, 0, 1, 0x6B, 0x33, 0x43, (byte)0xCF},
			java.util.Arrays.copyOfRange(packet, offered, length));
	}

	@Test
	void reportsTooSmallBuffer () {
		assertEquals(Ngtcp2.ERR_NOBUF, Ngtcp2.writeVersionNegotiation(new byte[8], 0, DCID, SCID, new int[] {1}));
	}
}

package com.hirshi001.quicgdx.ngtcp2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;

class Ngtcp2CryptoTest {
	private static final byte[] SECRET = "a secret only the server knows!!".getBytes(StandardCharsets.US_ASCII);
	private static final byte[] CID = {1, 2, 3, 4, 5, 6, 7, 8};

	private static byte[] hmacSha256 (byte[] key, byte[]... data) throws Exception {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(key, "HmacSHA256"));
		for (byte[] part : data)
			mac.update(part);
		return mac.doFinal();
	}

	/** HKDF (RFC 5869) with SHA-256, for outputs of at most one hash length, computed by the JDK instead of OpenSSL. */
	private static byte[] hkdfSha256 (byte[] secret, byte[] salt, byte[] info, int length) throws Exception {
		byte[] pseudoRandomKey = hmacSha256(salt, secret);
		return Arrays.copyOf(hmacSha256(pseudoRandomKey, info, new byte[] {1}), length);
	}

	@Test
	void bundlesTheExpectedTlsLibrary () {
		String version = Ngtcp2Crypto.tlsLibraryVersion();
		assertTrue(version.startsWith("OpenSSL " + System.getProperty("quicgdx.openssl.version") + " "), version);
	}

	@Test
	void statelessResetTokenMatchesAnIndependentHkdf () throws Exception {
		byte[] token = new byte[Ngtcp2Crypto.STATELESS_RESET_TOKENLEN];
		assertEquals(0, Ngtcp2Crypto.generateStatelessResetToken(token, SECRET, CID));

		byte[] info = "stateless_reset".getBytes(StandardCharsets.US_ASCII);
		assertArrayEquals(hkdfSha256(SECRET, CID, info, Ngtcp2Crypto.STATELESS_RESET_TOKENLEN), token);
	}

	@Test
	void statelessResetTokenDependsOnConnectionIdAndSecret () {
		byte[] token = new byte[Ngtcp2Crypto.STATELESS_RESET_TOKENLEN];
		byte[] otherCid = new byte[Ngtcp2Crypto.STATELESS_RESET_TOKENLEN];
		byte[] otherSecret = new byte[Ngtcp2Crypto.STATELESS_RESET_TOKENLEN];
		Ngtcp2Crypto.generateStatelessResetToken(token, SECRET, CID);
		Ngtcp2Crypto.generateStatelessResetToken(otherCid, SECRET, new byte[] {8, 7, 6, 5, 4, 3, 2, 1});
		Ngtcp2Crypto.generateStatelessResetToken(otherSecret, "a different secret".getBytes(StandardCharsets.US_ASCII), CID);

		assertFalse(Arrays.equals(token, otherCid));
		assertFalse(Arrays.equals(token, otherSecret));
	}

	@Test
	void validatesArgumentsBeforeCallingNativeCode () {
		byte[] token = new byte[Ngtcp2Crypto.STATELESS_RESET_TOKENLEN];
		assertThrows(IllegalArgumentException.class,
			() -> Ngtcp2Crypto.generateStatelessResetToken(new byte[Ngtcp2Crypto.STATELESS_RESET_TOKENLEN - 1], SECRET, CID));
		assertThrows(IllegalArgumentException.class,
			() -> Ngtcp2Crypto.generateStatelessResetToken(token, SECRET, new byte[Ngtcp2.MAX_CIDLEN + 1]));
	}
}

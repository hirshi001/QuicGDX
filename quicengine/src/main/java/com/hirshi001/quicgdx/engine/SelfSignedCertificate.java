package com.hirshi001.quicgdx.engine;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import com.badlogic.gdx.utils.GdxRuntimeException;
import com.hirshi001.quicgdx.ngtcp2.NativeTls;

/**
 * A certificate signed by its own key instead of by a certificate authority, with that key. A server can use one without
 * owning a domain name; clients then cannot check it the usual way, and are instead given its {@link #sha256() hash} in
 * {@link EngineConnectOptions#serverCertificateHashes}.
 */
public final class SelfSignedCertificate {
	private static final String KEY_HEADER = "-----BEGIN PRIVATE KEY-----";

	public final String certificatePem;
	public final String privateKeyPem;

	private SelfSignedCertificate (String certificatePem, String privateKeyPem) {
		this.certificatePem = certificatePem;
		this.privateKeyPem = privateKeyPem;
	}

	/**
	 * Generates a new key and certificate, valid from now.
	 *
	 * @param host the host name or IP address clients will connect to
	 * @param days how long the certificate is valid for. Browsers only accept a certificate by its hash if this is at most 14.
	 */
	public static SelfSignedCertificate generate (String host, int days) {
		if (host == null || host.isEmpty()) throw new IllegalArgumentException("host must not be empty");
		if (days < 1) throw new IllegalArgumentException("days must be at least 1: " + days);
		String pem = NativeTls.newSelfSigned(host, days);
		int keyStart = pem == null ? -1 : pem.indexOf(KEY_HEADER);
		if (keyStart < 0) throw new GdxRuntimeException("Could not generate a certificate for " + host);
		return new SelfSignedCertificate(pem.substring(0, keyStart), pem.substring(keyStart));
	}

	/** The certificate in DER form, which is what {@link QuicEngineConfig#trustedCertificates} takes. */
	public byte[] certificateDer () {
		StringBuilder base64 = new StringBuilder();
		for (String line : certificatePem.split("\n")) {
			if (!line.startsWith("-----")) base64.append(line.trim());
		}
		return decodeBase64(base64);
	}

	/** Decodes Base64. Java's own decoder is missing from Android before 8.0. */
	static byte[] decodeBase64 (CharSequence text) {
		int length = text.length();
		while (length > 0 && text.charAt(length - 1) == '=')
			length--;
		byte[] out = new byte[length * 3 / 4];
		int bits = 0, count = 0, at = 0;
		for (int i = 0; i < length; i++) {
			char c = text.charAt(i);
			int value = c >= 'A' && c <= 'Z' ? c - 'A' : c >= 'a' && c <= 'z' ? c - 'a' + 26
				: c >= '0' && c <= '9' ? c - '0' + 52 : c == '+' ? 62 : c == '/' ? 63 : -1;
			if (value < 0) throw new IllegalArgumentException("Not Base64: '" + c + "'");
			bits = bits << 6 | value;
			count += 6;
			if (count >= 8) {
				count -= 8;
				out[at++] = (byte)(bits >> count);
			}
		}
		return out;
	}

	/** The SHA-256 hash of the certificate, which is what clients are given to recognise it by. */
	public byte[] sha256 () {
		try {
			return MessageDigest.getInstance("SHA-256").digest(certificateDer());
		} catch (NoSuchAlgorithmException ex) {
			throw new GdxRuntimeException(ex);
		}
	}
}

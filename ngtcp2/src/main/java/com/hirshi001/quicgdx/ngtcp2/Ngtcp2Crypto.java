package com.hirshi001.quicgdx.ngtcp2;

/**
 * Static bindings to ngtcp2's crypto helper library, which performs QUIC's cryptography using the bundled TLS library
 * (OpenSSL). The native library is loaded and the TLS library initialised when this class is first used.
 */
public final class Ngtcp2Crypto {
	/** The length of a stateless reset token, in bytes. */
	public static final int STATELESS_RESET_TOKENLEN = 16;

	static {
		NativeLibrary.load();
		if (init() != 0) throw new IllegalStateException("Could not initialise the TLS library");
	}

	private Ngtcp2Crypto () {
	}

	// @off
	/*JNI
	#include <ngtcp2/ngtcp2.h>
	#include <ngtcp2/ngtcp2_crypto.h>
	#include <ngtcp2/ngtcp2_crypto_ossl.h>
	#include <openssl/crypto.h>
	*/

	private static native int init (); /*
		return ngtcp2_crypto_ossl_init();
	*/

	/** The name and version of the bundled TLS library, such as {@code "OpenSSL 3.5.10 ..."}. */
	public static native String tlsLibraryVersion (); /*
		return env->NewStringUTF(OpenSSL_version(OPENSSL_VERSION));
	*/

	/**
	 * Derives the stateless reset token for a Connection ID. An endpoint that has lost a connection's state sends this token
	 * to tell the peer to give up, and it can only do so if the token is derived from the Connection ID alone.
	 *
	 * @param token receives the token in its first {@link #STATELESS_RESET_TOKENLEN} bytes
	 * @param secret a secret known only to this endpoint, and kept for as long as its Connection IDs are in use
	 * @param cid the Connection ID, at most {@link Ngtcp2#MAX_CIDLEN} bytes
	 * @return 0 on success, or -1 on failure
	 */
	public static int generateStatelessResetToken (byte[] token, byte[] secret, byte[] cid) {
		if (token.length < STATELESS_RESET_TOKENLEN) throw new IllegalArgumentException("token too short: " + token.length);
		if (cid.length > Ngtcp2.MAX_CIDLEN) throw new IllegalArgumentException("cid too long: " + cid.length);
		return generateStatelessResetToken(token, secret, secret.length, cid, cid.length);
	}

	private static native int generateStatelessResetToken (byte[] token, byte[] secret, int secretLength, byte[] cid,
		int cidLength); /*
		ngtcp2_cid ngtcp2Cid;
		ngtcp2_cid_init(&ngtcp2Cid, (const uint8_t*)cid, (size_t)cidLength);
		return ngtcp2_crypto_generate_stateless_reset_token((uint8_t*)token, (const uint8_t*)secret, (size_t)secretLength,
			&ngtcp2Cid);
	*/
}

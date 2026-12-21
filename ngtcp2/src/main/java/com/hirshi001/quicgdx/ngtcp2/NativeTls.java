package com.hirshi001.quicgdx.ngtcp2;

/**
 * TLS contexts, which hold what connections need for their handshakes: for a client the authorities it trusts, for a server
 * its certificate, key and application protocols. A context is a native object identified by a handle, and must be
 * {@link #free freed} once no connection made from it remains.
 */
public final class NativeTls {
	static {
		NativeLibrary.load();
	}

	private NativeTls () {
	}

	// @off
	/*JNI
	#include "quicgdx_native.h"
	#include <stdlib.h>
	*/

	/** Creates a client context that trusts no authority until some are added. Returns 0 on failure. */
	public static native long newClient (); /*
		return (jlong)qg_tls_client_new();
	*/

	/**
	 * Makes a client context trust a certificate authority.
	 *
	 * @param der the authority's certificate in DER form, in the first {@code length} bytes
	 * @return false if it is not a usable certificate
	 */
	public static native boolean addTrusted (long tls, byte[] der, int length); /*
		return qg_tls_add_trusted((QgTls*)tls, (const uint8_t*)der, (size_t)length);
	*/

	/**
	 * Creates a server context.
	 *
	 * @param certificateChainPem the server's certificate, followed by any intermediate certificates, as PEM
	 * @param privateKeyPem the certificate's private key as PEM
	 * @param alpn the application protocols to accept, most preferred first, each preceded by its length in one byte
	 * @return 0 if the certificate or key is unusable
	 */
	public static native long newServer (String certificateChainPem, String privateKeyPem, byte[] alpn, int alpnLength); /*
		return (jlong)qg_tls_server_new(certificateChainPem, privateKeyPem, (const uint8_t*)alpn, (size_t)alpnLength);
	*/

	public static native void free (long tls); /*
		qg_tls_free((QgTls*)tls);
	*/

	/**
	 * Generates a key pair and a certificate for it, signed by itself, valid from now.
	 *
	 * @return the certificate followed by the private key, both as PEM, or null on failure
	 */
	public static native String newSelfSigned (String host, int days); /*
		char* pem = qg_self_signed(host, days);
		if (pem == NULL) return NULL;
		jstring result = env->NewStringUTF(pem);
		free(pem);
		return result;
	*/
}

package com.hirshi001.quicgdx;

/** Where and how a {@link QuicClient} connects. Fields can be set directly. */
public class ConnectOptions {
	/** The server's host name, which its certificate is checked against, or its IP address. */
	public String host;
	public int port;

	/** The path of the WebTransport endpoint on the server. Ignored by raw QUIC connections. */
	public String path = "/";

	/**
	 * The name of the application's protocol (ALPN), which the server must also be configured with. Ignored by WebTransport
	 * connections, which always negotiate HTTP/3.
	 */
	public String applicationProtocol = "quicgdx";

	/**
	 * SHA-256 hashes of the certificates to accept from the server. If set, a certificate matching one of them is trusted
	 * without the usual chain of authorities, which is how to connect to a server with a self-signed certificate. Browsers
	 * only honour this for certificates valid for at most 14 days. If null, the platform's trusted authorities are used.
	 */
	public byte[][] serverCertificateHashes;

	public ConnectOptions () {
	}

	public ConnectOptions (String host, int port) {
		this.host = host;
		this.port = port;
	}
}

package com.hirshi001.quicgdx.engine;

/** How a {@link QuicEngine} connects to a server. Fields can be set directly. */
public class EngineConnectOptions {
	/**
	 * The server's host name or IP address, which its certificate is checked against. It is not resolved or connected to:
	 * where the connection's datagrams go is given to {@link QuicEngine#connect} separately.
	 */
	public String host;

	/** The name of the application's protocol (ALPN), which the server must also be configured with. */
	public String applicationProtocol = "quicgdx";

	/**
	 * SHA-256 hashes of the certificates to accept from the server. If set, a certificate matching one of them is trusted
	 * without the usual chain of authorities, which is how to connect to a server with a self-signed certificate. If null,
	 * the engine's trusted authorities are used.
	 */
	public byte[][] serverCertificateHashes;

	public EngineConnectOptions () {
	}

	public EngineConnectOptions (String host) {
		this.host = host;
	}
}

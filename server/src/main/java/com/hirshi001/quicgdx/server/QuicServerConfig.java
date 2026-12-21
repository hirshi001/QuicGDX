package com.hirshi001.quicgdx.server;

/** How a {@link NativeQuicServer} is set up. Fields can be set directly. */
public class QuicServerConfig {
	/** The UDP port to listen on, or 0 for any free one, which {@link NativeQuicServer#port()} then reports. */
	public int port;
	/** The address of the network interface to listen on, or null for all of them. */
	public String bindAddress;

	/**
	 * The certificate that identifies the server, followed by any intermediate certificates, as PEM. A server without a
	 * domain name can use a {@link com.hirshi001.quicgdx.engine.SelfSignedCertificate}, whose hash clients are then given.
	 */
	public String certificateChainPem;
	/** The private key of the certificate, as PEM. */
	public String privateKeyPem;

	/**
	 * The name of the application's protocol, which raw QUIC clients must ask for in
	 * {@link com.hirshi001.quicgdx.ConnectOptions#applicationProtocol}.
	 */
	public String applicationProtocol = "quicgdx";
	/** Whether WebTransport clients, which is to say browsers, are accepted as well as raw QUIC ones. */
	public boolean webTransport = true;

	/** How long a connection may go without hearing from its client before it is closed. */
	public long idleTimeoutMillis = 30_000;

	public QuicServerConfig () {
	}

	public QuicServerConfig (int port, String certificateChainPem, String privateKeyPem) {
		this.port = port;
		this.certificateChainPem = certificateChainPem;
		this.privateKeyPem = privateKeyPem;
	}
}

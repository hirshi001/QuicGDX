package com.hirshi001.quicgdx.engine;

/** How a {@link NativeQuicEngine} behaves. Fields can be set directly, and are read once, when the engine is created. */
public class QuicEngineConfig {
	/**
	 * The certificate that identifies this endpoint to clients, followed by any intermediate certificates, as PEM. Needed,
	 * with {@link #privateKeyPem}, to accept connections; an engine that only connects out can leave both null.
	 */
	public String certificateChainPem;
	/** The private key of the certificate, as PEM. */
	public String privateKeyPem;

	/**
	 * The application protocols (ALPN) to accept from clients, most preferred first. A client must ask for one of them in
	 * {@link EngineConnectOptions#applicationProtocol}.
	 */
	public String[] applicationProtocols = {"quicgdx"};

	/**
	 * The certificate authorities to trust when connecting to servers, each in DER form. If null, those the Java runtime
	 * trusts are used. Not consulted for a connection that sets
	 * {@link EngineConnectOptions#serverCertificateHashes}.
	 */
	public byte[][] trustedCertificates;

	/** Shapes the Connection IDs the engine gives its connections. If null, they are entirely random. */
	public ConnectionIdGenerator connectionIdGenerator;

	/** How long a connection may go without hearing from its peer before it is closed. */
	public long idleTimeoutMillis = 30_000;
	/** How long a connection may take to be established before it is given up on. */
	public long handshakeTimeoutMillis = 10_000;

	/** How many bytes the peer may send on one stream ahead of the application being handed them. */
	public long maxStreamData = 1 << 20;
	/** How many bytes the peer may send across all streams ahead of the application being handed them. */
	public long maxConnectionData = 4 << 20;
	/** How many streams of each kind, bidirectional and one-way, the peer may have open at once. */
	public long maxStreams = 100;
	/**
	 * The largest packet, in bytes of UDP payload, that peers are told they may send. Anything longer that arrives is
	 * dropped unread. From 1200, the least QUIC allows, to 65527. Packets on the internet do not get past about 1500.
	 */
	public int maxPacketSize = 1500;
}

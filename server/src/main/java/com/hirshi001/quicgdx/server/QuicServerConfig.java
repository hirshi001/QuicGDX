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

	/**
	 * The largest packet, in bytes of UDP payload, that clients are told they may send. Anything longer that arrives is
	 * dropped unread. From 1200 to 65527.
	 */
	public int maxPacketSize = 1500;

	/**
	 * For a {@link ShardedQuicServer}: how many datagrams its socket's thread takes at a time before waking the shards
	 * they are for. More means fewer wake-ups under load; a datagram waits no longer than it takes to read the rest of
	 * its batch. From 1 to 1024.
	 */
	public int receiveBatchSize = 32;

	/**
	 * For a {@link ShardedQuicServer}: how many datagrams may be waiting for one shard, between the socket's thread
	 * taking them and the shard's own thread reading them. Datagrams that arrive for a shard that is this far behind are
	 * dropped, which QUIC recovers from as it does from loss on the network. A full queue holds this many times
	 * {@link #maxPacketSize} bytes, about 12 MB a shard by default. From 1 to 1048576.
	 */
	public int shardQueueSize = 8192;

	/**
	 * For a {@link ShardedQuicServer}: how many emptied datagram buffers each shard keeps to be filled again, so that
	 * none is made for a datagram while the shard keeps up. Each is {@link #maxPacketSize} bytes, so the default holds
	 * about 1.5 MB a shard. A shard that falls further behind than this has new buffers made for it, and the extra ones
	 * are let go once it has caught up. Rounded up to a power of two, and no more than {@link #shardQueueSize} are ever
	 * of use. From 1 to 1048576.
	 */
	public int datagramPoolSize = 1024;

	public QuicServerConfig () {
	}

	/** A copy, which later changes to {@code other} leave alone. */
	public QuicServerConfig (QuicServerConfig other) {
		port = other.port;
		bindAddress = other.bindAddress;
		certificateChainPem = other.certificateChainPem;
		privateKeyPem = other.privateKeyPem;
		applicationProtocol = other.applicationProtocol;
		webTransport = other.webTransport;
		idleTimeoutMillis = other.idleTimeoutMillis;
		maxPacketSize = other.maxPacketSize;
		receiveBatchSize = other.receiveBatchSize;
		datagramPoolSize = other.datagramPoolSize;
		shardQueueSize = other.shardQueueSize;
	}

	public QuicServerConfig (int port, String certificateChainPem, String privateKeyPem) {
		this.port = port;
		this.certificateChainPem = certificateChainPem;
		this.privateKeyPem = privateKeyPem;
	}
}

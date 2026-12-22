package com.hirshi001.quicgdx.server;

/**
 * How a {@link ShardedQuicServer} is set up: everything a {@link QuicServerConfig} has, and what only a server with
 * several threads needs. Fields can be set directly.
 */
public class ShardedQuicServerConfig extends QuicServerConfig {
	/**
	 * How many datagrams the socket's thread takes at a time before waking the shards
	 * they are for. More means fewer wake-ups under load; a datagram waits no longer than it takes to read the rest of
	 * its batch. From 1 to 1024.
	 */
	public int receiveBatchSize = 32;

	/**
	 * How many datagrams may be waiting for one shard, between the socket's thread
	 * taking them and the shard's own thread reading them. Datagrams that arrive for a shard that is this far behind are
	 * dropped, which QUIC recovers from as it does from loss on the network. A full queue holds this many times
	 * {@link #maxPacketSize} bytes, about 12 MB a shard by default. From 1 to 1048576.
	 */
	public int shardQueueSize = 8192;

	/**
	 * How many emptied datagram buffers each shard keeps to be filled again, so that
	 * none is made for a datagram while the shard keeps up. Each is {@link #maxPacketSize} bytes, so the default holds
	 * about 1.5 MB a shard. A shard that falls further behind than this has new buffers made for it, and the extra ones
	 * are let go once it has caught up. Rounded up to a power of two, and no more than {@link #shardQueueSize} are ever
	 * of use. From 1 to 1048576.
	 */
	public int datagramPoolSize = 1024;

	public ShardedQuicServerConfig () {
	}

	/**
	 * A copy, which later changes to {@code other} leave alone. What a plain {@link QuicServerConfig} does not say is left
	 * as it is by default.
	 */
	public ShardedQuicServerConfig (QuicServerConfig other) {
		super(other);
		if (other instanceof ShardedQuicServerConfig) {
			ShardedQuicServerConfig sharded = (ShardedQuicServerConfig)other;
			receiveBatchSize = sharded.receiveBatchSize;
			shardQueueSize = sharded.shardQueueSize;
			datagramPoolSize = sharded.datagramPoolSize;
		}
	}

	public ShardedQuicServerConfig (int port, String certificateChainPem, String privateKeyPem) {
		super(port, certificateChainPem, privateKeyPem);
	}
}

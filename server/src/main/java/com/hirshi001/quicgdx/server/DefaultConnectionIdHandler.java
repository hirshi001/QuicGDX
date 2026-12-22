package com.hirshi001.quicgdx.server;

import java.nio.ByteBuffer;
import java.security.SecureRandom;

/**
 * The {@link ConnectionIdHandler} a {@link ShardedQuicServer} uses unless given another. The first byte of an ID is the
 * shard's number, and the next two are a check on the rest, computed with a secret, by which the handler knows its own IDs
 * from those clients make up. The other thirteen bytes stay random.
 */
public final class DefaultConnectionIdHandler implements ConnectionIdHandler {
	private final long secret = new SecureRandom().nextLong();

	@Override
	public void create (int shard, byte[] connectionId) {
		connectionId[0] = (byte)shard;
		long h = secret ^ shard;
		for (int i = 3; i < LENGTH; i++)
			h = mix(h, connectionId[i]);
		connectionId[1] = (byte)(h >>> 40);
		connectionId[2] = (byte)(h >>> 48);
	}

	@Override
	public int shardOf (ByteBuffer packet, int offset) {
		int shard = packet.get(offset) & 0xFF;
		long h = secret ^ shard;
		for (int i = 3; i < LENGTH; i++)
			h = mix(h, packet.get(offset + i));
		if (packet.get(offset + 1) != (byte)(h >>> 40) || packet.get(offset + 2) != (byte)(h >>> 48)) return -1;
		return shard;
	}

	private static long mix (long h, byte b) {
		h = (h ^ (b & 0xFF)) * 0x9E3779B97F4A7C15L;
		return h ^ (h >>> 29);
	}
}

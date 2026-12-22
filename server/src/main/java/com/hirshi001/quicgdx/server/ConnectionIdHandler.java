package com.hirshi001.quicgdx.server;

import java.nio.ByteBuffer;

/**
 * Decides how a {@link ShardedQuicServer}'s Connection IDs say which shard a connection is on. Clients put one of these
 * IDs at the front of every packet, and it is all the server has to go on when sorting packets among its shards.
 * <p>
 * Both methods are called from several threads at once.
 */
public interface ConnectionIdHandler {
	/** How long the Connection IDs handed to these methods are, in bytes. */
	int LENGTH = 16;

	/**
	 * Makes a Connection ID for a connection on a shard.
	 * @param shard the number of the shard, from 0 to 255
	 * @param connectionId {@link #LENGTH} random bytes. Change as few as it takes for {@link #shardOf} to give back
	 *           {@code shard} for the result; the rest keep IDs from colliding or being guessed.
	 */
	void create (int shard, byte[] connectionId);

	/**
	 * Says which shard a Connection ID was {@linkplain #create created} for. It will also be asked about IDs it did not
	 * create, which clients make up at random for their first packets: for those it should answer -1, though a wrong
	 * answer now and then does no harm beyond putting a new connection on a shard that was not the server's choice.
	 * @param packet holds the ID, {@link #LENGTH} bytes starting at {@code offset}. Its position and limit must be left
	 *           alone.
	 * @return the shard's number, or -1 if the ID is not one this handler created
	 */
	int shardOf (ByteBuffer packet, int offset);
}

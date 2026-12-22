package com.hirshi001.quicgdx.engine;

/**
 * Has a say in the Connection IDs an engine gives its connections. Peers put one of these IDs at the front of every packet
 * they send, so an ID can carry information that whatever receives packets on the engine's behalf can read without
 * knowing anything else about the connection, such as which of several engines sharing a socket the packet is for.
 */
public interface ConnectionIdGenerator {
	/**
	 * Called each time a connection needs a Connection ID, of which it has several over its life.
	 * @param connectionId random bytes, as many as an ID is long. Any may be changed; what is here on return is the ID.
	 *           Enough should be left random that IDs do not collide and cannot be guessed.
	 */
	void generate (byte[] connectionId);
}

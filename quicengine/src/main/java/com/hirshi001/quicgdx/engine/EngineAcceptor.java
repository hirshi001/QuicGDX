package com.hirshi001.quicgdx.engine;

/** Decides what a server does with each incoming connection. */
public interface EngineAcceptor {
	/**
	 * A peer has connected and completed its handshake.
	 *
	 * @return the listener for the connection, or null to refuse it
	 */
	EngineConnectionListener accept (EngineConnection connection);
}

package com.hirshi001.quicgdx;

/** Decides what a server does with each incoming connection. */
public interface ConnectionAcceptor {
	/**
	 * A peer has connected and completed its handshake.
	 *
	 * @return the listener for the connection, or null to refuse it
	 */
	ConnectionListener accept (QuicConnection connection);
}

package com.hirshi001.quicgdx.server;

import com.badlogic.gdx.utils.Disposable;
import com.hirshi001.quicgdx.ConnectionAcceptor;

/**
 * Accepts connections from both raw QUIC clients and WebTransport clients (browsers), and presents them alike.
 * {@link com.hirshi001.quicgdx.QuicConnection#protocol()} tells them apart where that matters.
 * <p>
 * Disposing the server closes its connections and stops it accepting more.
 */
public interface QuicServer extends Disposable {
	/**
	 * Sets what happens to incoming connections. Until an acceptor is set, and whenever it is null, they are refused.
	 */
	void setAcceptor (ConnectionAcceptor acceptor);

	/**
	 * Does all pending work: sends what is queued, processes what has arrived, and calls the acceptor and listeners. Call
	 * this regularly, such as once per server tick. Nothing happens between calls.
	 */
	void update ();
}

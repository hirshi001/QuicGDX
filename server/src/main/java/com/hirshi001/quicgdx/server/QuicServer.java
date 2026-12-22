package com.hirshi001.quicgdx.server;

import com.badlogic.gdx.utils.Disposable;
import com.hirshi001.quicgdx.ConnectionAcceptor;

/**
 * Accepts connections from both raw QUIC clients and WebTransport clients (browsers), and presents them alike.
 * {@link com.hirshi001.quicgdx.QuicConnection#protocol()} tells them apart where that matters.
 * <p>
 * A server does nothing until it is {@linkplain #start() started}. Disposing it closes its connections and stops it
 * accepting more.
 */
public interface QuicServer extends Disposable {
	/**
	 * Begins accepting clients. Until this is called no client gets an answer. Set the acceptor first, or clients that
	 * arrive before it is set are refused.
	 * @throws IllegalStateException if the server was already started, or was disposed
	 */
	void start ();

	/**
	 * Sets what happens to incoming connections. Until an acceptor is set, and whenever it is null, they are refused.
	 */
	void setAcceptor (ConnectionAcceptor acceptor);

	/**
	 * Does all pending work: sends what is queued, processes what has arrived, and calls the acceptor and listeners. Call
	 * this regularly, such as once per server tick. Nothing happens between calls.
	 * @throws IllegalStateException if the server has not been started
	 */
	void update ();
}

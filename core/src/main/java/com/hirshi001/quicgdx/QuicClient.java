package com.hirshi001.quicgdx;

import com.badlogic.gdx.utils.Disposable;

/**
 * Makes outgoing connections. Each platform has its own implementation: raw QUIC on desktop and Android, WebTransport in the
 * browser. A game creates the one for its platform in its launcher and uses it through this interface.
 * <p>
 * Disposing the client closes its connections.
 */
public interface QuicClient extends Disposable {
	/**
	 * Starts connecting. The returned connection is not yet established: {@link ConnectionListener#onConnected} follows if it
	 * succeeds, and {@link ConnectionListener#onClosed} if it does not.
	 *
	 * @param listener receives the connection's events; may be null
	 */
	QuicConnection connect (ConnectOptions options, ConnectionListener listener);

	/**
	 * Does all pending work: sends what is queued, processes what has arrived, and calls listeners. Call this regularly, such
	 * as once per frame. Nothing happens between calls.
	 */
	void update ();
}

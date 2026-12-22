package com.hirshi001.quicgdx.engine;

import java.net.SocketAddress;
import java.nio.ByteBuffer;

import com.badlogic.gdx.utils.Disposable;
import com.hirshi001.quicgdx.transport.DatagramTransport;

/**
 * A QUIC endpoint without I/O. It holds any number of connections, both ones it started and ones it accepted, and turns
 * received datagrams into listener events and application writes into datagrams to send.
 * <p>
 * The caller drives it with a loop of three steps:
 * <ol>
 * <li>Pass each datagram that has arrived, such as from {@link DatagramTransport#receive}, to {@link #receive}.</li>
 * <li>Call {@link #advance}, which sends everything that is ready.</li>
 * <li>Wait until another datagram arrives or the time {@code advance} returned is reached, whichever is first.</li>
 * </ol>
 * Listeners are only ever called from inside {@code receive} and {@code advance}.
 * <p>
 * Times are in nanoseconds on any clock that never goes backwards, such as {@link System#nanoTime()}, and must come from the
 * same clock on every call. Supplying them makes an engine's behaviour repeatable in tests.
 * <p>
 * An engine is not thread safe. All calls, including those on its connections and streams, must come from one thread at a
 * time.
 */
public interface QuicEngine extends Disposable {
	/**
	 * Sets what happens to incoming connections. Until an acceptor is set, and whenever it is null, they are refused.
	 */
	void setAcceptor (EngineAcceptor acceptor);

	/**
	 * Starts a connection to a peer. Its first datagrams are sent by the next call to {@link #advance}.
	 *
	 * @param peer where to send the connection's datagrams. {@link EngineConnectOptions#host} is still used, to check the server's
	 *           certificate, but the host and port in {@code options} are not resolved or connected to.
	 * @param listener receives the connection's events; may be null
	 */
	EngineConnection connect (SocketAddress peer, EngineConnectOptions options, EngineConnectionListener listener, long nowNanos);

	/**
	 * Processes one received datagram, the remaining bytes of {@code packet}. Datagrams that belong to no connection and do
	 * not start one are ignored.
	 * <p>
	 * The buffer is only read during this call.
	 */
	void receive (SocketAddress from, ByteBuffer packet, long nowNanos);

	/**
	 * Handles every timer that has expired, then sends every datagram that is ready through {@code transport}. Only
	 * {@link DatagramTransport#send} is called; receiving is left to the caller.
	 *
	 * @return the time at which this must be called again even if nothing else happens, or {@link Long#MAX_VALUE} if there is
	 *         nothing to wait for
	 */
	long advance (long nowNanos, DatagramTransport transport);

	/**
	 * How many connections the engine holds, counting those still being established and those that have closed but are
	 * not yet forgotten.
	 */
	int connectionCount ();

	/**
	 * Sets something to be told when the engine is given work between calls: when the application writes to a stream,
	 * sends a datagram, or opens or closes something, at a time when {@link #advance} was not about to be called anyway.
	 * It is for a caller that sleeps until the time {@code advance} returned, which would otherwise not know to call it
	 * sooner. The listener is called on the thread that did the work, possibly many times before the next
	 * {@code advance}, and must not call back into the engine. May be null.
	 */
	void setWakeListener (Runnable listener);
}

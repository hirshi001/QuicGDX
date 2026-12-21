/**
 * The QUIC engine: the protocol with no I/O attached. An engine never opens a socket, starts a thread or reads the clock. Its
 * caller hands it the datagrams that arrive and the current time, and it hands back the datagrams to send.
 * <p>
 * That makes it usable with any {@link com.hirshi001.quicgdx.transport.DatagramTransport}: a UDP socket, a wrapper around a
 * Netty channel, or a direct link between two engines in the same process.
 */
package com.hirshi001.quicgdx.engine;

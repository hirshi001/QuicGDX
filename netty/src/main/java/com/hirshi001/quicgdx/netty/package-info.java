/**
 * Servers and clients that run on <a href="https://netty.io">Netty</a> event loops instead of being updated by the game.
 * A {@link com.hirshi001.quicgdx.netty.NettyQuicServer} or {@link com.hirshi001.quicgdx.netty.NettyQuicClient} uses a
 * Netty datagram channel as its socket and one of the channel's event loop as its only thread: packets are handled as they
 * arrive, timers are scheduled on the loop, and every listener is called on it.
 */
package com.hirshi001.quicgdx.netty;

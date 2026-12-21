/**
 * The lowest layer: a socket-like abstraction that sends and receives datagrams, over UDP, an in-process link, or anything an
 * application supplies. Nothing here knows about QUIC. The engine layer is built on it, and not the other way round.
 */
package com.hirshi001.quicgdx.transport;

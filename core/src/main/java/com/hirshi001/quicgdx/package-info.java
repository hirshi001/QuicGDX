/**
 * The QuicGdx API that games use, identical on every platform: connections, streams and datagrams, whether carried by raw
 * QUIC (desktop, Android) or by WebTransport (browsers). Everything here must stay GWT and TeaVM compatible.
 * <p>
 * Nothing in this package blocks, and nothing calls back from another thread. A {@link com.hirshi001.quicgdx.QuicClient} or
 * server is driven by calling its {@code update()} method, typically once per frame, and every listener method is called from
 * inside that call.
 */
package com.hirshi001.quicgdx;

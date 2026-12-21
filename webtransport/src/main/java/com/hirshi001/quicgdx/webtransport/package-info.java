/**
 * WebTransport over HTTP/3, the protocol browsers use to reach a QUIC server, layered on the QUIC engine. Give a
 * {@link com.hirshi001.quicgdx.webtransport.WebTransportHandler} the connections an engine accepts for the {@code h3}
 * application protocol, and it turns each into a {@link com.hirshi001.quicgdx.webtransport.WebTransportSession}.
 * <p>
 * Only the server side is provided: browsers bring their own client.
 */
package com.hirshi001.quicgdx.webtransport;

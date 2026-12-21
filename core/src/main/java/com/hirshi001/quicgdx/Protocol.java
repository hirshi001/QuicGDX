package com.hirshi001.quicgdx;

/** What carries a {@link QuicConnection}. Both offer the same streams and datagrams. */
public enum Protocol {
	/** A QUIC connection used directly. */
	QUIC,
	/** A WebTransport session, which is how browsers reach QUIC: streams and datagrams tunnelled through HTTP/3. */
	WEBTRANSPORT
}

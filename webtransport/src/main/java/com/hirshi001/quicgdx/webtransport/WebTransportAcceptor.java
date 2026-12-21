package com.hirshi001.quicgdx.webtransport;

/** Decides what a server does with each WebTransport session a client asks for. */
public interface WebTransportAcceptor {
	/**
	 * A client has asked to open a session. What it asked for is in {@link WebTransportSession#path()},
	 * {@link WebTransportSession#authority()} and {@link WebTransportSession#origin()}; a server reachable from browsers
	 * should check the origin is a site it expects. The session can be used straight away.
	 *
	 * @return the listener for the session, or null to refuse it
	 */
	WebTransportSessionListener accept (WebTransportSession session);
}

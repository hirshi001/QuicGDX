package com.hirshi001.quicgdx.webtransport;

import com.hirshi001.quicgdx.engine.EngineAcceptor;
import com.hirshi001.quicgdx.engine.EngineConnection;
import com.hirshi001.quicgdx.engine.EngineConnectionListener;

/**
 * Serves WebTransport on the connections of a QUIC engine. The engine must be configured to accept {@link #PROTOCOL}.
 * <p>
 * An engine that serves nothing else can be given the handler itself as its acceptor. One that also serves its own protocol
 * over raw QUIC chooses per connection:
 *
 * <pre>
 * engine.setAcceptor(connection -&gt; WebTransportHandler.PROTOCOL.equals(connection.applicationProtocol())
 * 	? handler.accept(connection) : myListener);
 * </pre>
 *
 * One session is served per connection at a time, which is how browsers use it unless asked to share connections.
 */
public final class WebTransportHandler implements EngineAcceptor {
	/** The application protocol (ALPN) of HTTP/3, which WebTransport clients connect with. */
	public static final String PROTOCOL = "h3";

	private final WebTransportAcceptor acceptor;

	public WebTransportHandler (WebTransportAcceptor acceptor) {
		if (acceptor == null) throw new IllegalArgumentException("acceptor must not be null");
		this.acceptor = acceptor;
	}

	/**
	 * Takes charge of a connection that has just been accepted.
	 *
	 * @return the listener the connection must be given, or null, refusing it, if it does not speak HTTP/3
	 */
	@Override
	public EngineConnectionListener accept (EngineConnection connection) {
		if (!PROTOCOL.equals(connection.applicationProtocol())) return null;
		Http3Connection http3 = new Http3Connection(false, acceptor);
		http3.start(connection);
		return http3;
	}
}

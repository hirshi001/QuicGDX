package com.hirshi001.quicgdx.webtransport;

import java.net.SocketAddress;

import com.hirshi001.quicgdx.engine.EngineConnectOptions;
import com.hirshi001.quicgdx.engine.QuicEngine;

/**
 * Opens the door to the WebTransport module's client end, which is kept out of its public API, for tests elsewhere that need
 * something to play the browser.
 */
public final class WebTransportTestClient {
	private WebTransportTestClient () {
	}

	/** Connects and asks for a session. The session is not open until the server has agreed. */
	public static WebTransportSession connect (QuicEngine engine, SocketAddress server, byte[] certificateHash, String path,
		WebTransportSessionListener listener) {
		EngineConnectOptions options = new EngineConnectOptions("localhost");
		options.applicationProtocol = WebTransportHandler.PROTOCOL;
		options.serverCertificateHashes = new byte[][] {certificateHash};
		Http3Connection http3 = new Http3Connection(true, null);
		engine.connect(server, options, http3, System.nanoTime());
		return http3.openSession("localhost", path, null, listener);
	}
}

package com.hirshi001.quicgdx.gwt;

import com.google.gwt.core.client.EntryPoint;
import com.google.gwt.user.client.Timer;
import com.hirshi001.quicgdx.web.BrowserScenario;

/**
 * The page that tries {@link GwtQuicClient} in a real browser: compiled by GWT, served by {@code BrowserClientTestServer} in
 * the server module's tests, and reporting to it. See the README for how to run it.
 */
public final class GwtBrowserTest implements EntryPoint {
	@Override
	public void onModuleLoad () {
		log("client: GWT");
		final BrowserScenario scenario = new BrowserScenario(new GwtQuicClient(), "127.0.0.1", port(), hash(),
			new BrowserScenario.Reporter() {
				@Override
				public void log (String line) {
					GwtBrowserTest.log(line);
				}
			});
		new Timer() {
			@Override
			public void run () {
				if (scenario.tick()) cancel();
			}
		}.scheduleRepeating(10);
	}

	private static native int port () /*-{
		return $wnd.QUICGDX_TEST.port;
	}-*/;

	private static native String hash () /*-{
		return $wnd.QUICGDX_TEST.hash;
	}-*/;

	private static native void log (String line) /*-{
		$doc.body.appendChild($doc.createTextNode(line + '\n'));
		$wnd.fetch('/log', {method: 'POST', body: line});
	}-*/;
}

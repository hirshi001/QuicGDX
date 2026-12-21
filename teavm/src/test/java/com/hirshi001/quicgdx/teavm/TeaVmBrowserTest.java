package com.hirshi001.quicgdx.teavm;

import org.teavm.jso.JSBody;
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;

import com.hirshi001.quicgdx.web.BrowserScenario;

/**
 * The page that tries {@link TeaVmQuicClient} in a real browser: compiled by TeaVM, served by
 * {@code BrowserClientTestServer} in the server module's tests, and reporting to it. See the README for how to run it.
 */
public final class TeaVmBrowserTest {
	private TeaVmBrowserTest () {
	}

	@JSFunctor
	public interface Tick extends JSObject {
		boolean run ();
	}

	public static void main (String[] args) {
		log("client: TeaVM");
		BrowserScenario scenario = new BrowserScenario(new TeaVmQuicClient(), "127.0.0.1", port(), hash(), TeaVmBrowserTest::log);
		every10Milliseconds(scenario::tick);
	}

	@JSBody(script = "return window.QUICGDX_TEST.port;")
	private static native int port ();

	@JSBody(script = "return window.QUICGDX_TEST.hash;")
	private static native String hash ();

	@JSBody(params = "line", script = "document.body.appendChild(document.createTextNode(line + '\\n'));"
		+ "fetch('/log', {method: 'POST', body: line});")
	private static native void log (String line);

	@JSBody(params = "tick", script = "var id = setInterval(function () { if (tick()) clearInterval(id); }, 10);")
	private static native void every10Milliseconds (Tick tick);
}

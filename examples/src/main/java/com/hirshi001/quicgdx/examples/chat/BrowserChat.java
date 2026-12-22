package com.hirshi001.quicgdx.examples.chat;

import org.teavm.jso.JSBody;
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;

import com.hirshi001.quicgdx.QuicClient;
import com.hirshi001.quicgdx.teavm.TeaVmQuicClient;

/**
 * The chat in a browser, compiled to JavaScript by TeaVM and run by the page in {@code chat-page/index.html}. The server,
 * which also serves the page, tells it the port and certificate to expect.
 * <p>
 * The page's address can carry a name, and something to say on arrival: {@code ?name=Ada&say=hello}.
 */
public final class BrowserChat {
	private BrowserChat () {
	}

	@JSFunctor
	public interface Action extends JSObject {
		void run ();
	}

	@JSFunctor
	public interface LineHandler extends JSObject {
		void handle (String line);
	}

	public static void main (String[] args) {
		String name = parameter("name");
		if (name == null) name = "web-" + (int)(Math.random() * 1000);
		// The only line that differs from the desktop: which kind of client to make.
		QuicClient client = new TeaVmQuicClient();
		ChatSession session = new ChatSession(client, "127.0.0.1", port(), Messages.fromHex(certificateHash()), name,
			BrowserChat::show);
		String greeting = parameter("say");
		if (greeting != null) session.say(greeting);

		whenTyped(session::say);
		// A game would call update() once per frame.
		everyFrame(client::update);
	}

	@JSBody(script = "return window.CHAT.port;")
	private static native int port ();

	@JSBody(script = "return window.CHAT.certificateHash;")
	private static native String certificateHash ();

	@JSBody(params = "name", script = "return new URLSearchParams(location.search).get(name);")
	private static native String parameter (String name);

	@JSBody(params = "line", script = "var log = document.getElementById('log');"
		+ "var entry = document.createElement('div'); entry.textContent = line; log.appendChild(entry);"
		+ "log.scrollTop = log.scrollHeight;")
	private static native void show (String line);

	@JSBody(params = "handler", script = "document.getElementById('form').addEventListener('submit', function (event) {"
		+ "event.preventDefault(); var input = document.getElementById('input'); handler(input.value); input.value = ''; });")
	private static native void whenTyped (LineHandler handler);

	@JSBody(params = "action", script = "setInterval(action, 16);")
	private static native void everyFrame (Action action);
}

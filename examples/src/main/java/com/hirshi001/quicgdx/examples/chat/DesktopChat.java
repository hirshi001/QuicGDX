package com.hirshi001.quicgdx.examples.chat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentLinkedQueue;

import com.hirshi001.quicgdx.QuicClient;
import com.hirshi001.quicgdx.client.NativeQuicClient;

/**
 * The chat on a desktop, in a console. Arguments: the server certificate's hash, as the server prints it, then optionally a
 * name, the server's host and its port.
 */
public final class DesktopChat {
	private DesktopChat () {
	}

	public static void main (String[] args) throws Exception {
		if (args.length < 1) {
			System.err.println("usage: certificateHash [name] [host] [port]");
			return;
		}
		byte[] certificateHash = Messages.fromHex(args[0]);
		String name = args.length > 1 ? args[1] : System.getProperty("user.name", "desktop");
		String host = args.length > 2 ? args[2] : "127.0.0.1";
		int port = args.length > 3 ? Integer.parseInt(args[3]) : 7777;

		// The library uses one thread, the one that calls update(). Waiting for the keyboard would hold that thread up, so it
		// is done on another, which only passes on what was typed.
		ConcurrentLinkedQueue<String> typed = new ConcurrentLinkedQueue<>();
		Thread keyboard = new Thread( () -> {
			try {
				BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
				for (String line; (line = in.readLine()) != null;)
					typed.add(line);
			} catch (IOException ignored) {
			}
			typed.add("/quit");
		}, "keyboard");
		keyboard.setDaemon(true);
		keyboard.start();

		QuicClient client = new NativeQuicClient();
		ChatSession session = new ChatSession(client, host, port, certificateHash, name, System.out::println);
		// A game would do this once per frame.
		while (!session.isClosed()) {
			for (String line; (line = typed.poll()) != null;)
				session.say(line);
			client.update();
			Thread.sleep(10);
		}
		client.dispose();
	}
}

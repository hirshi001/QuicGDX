package com.hirshi001.quicgdx.engine;

/** Reaches into the engine for tests in other modules, from the engine's own package. */
public final class EngineTesting {
	private EngineTesting () {
	}

	/**
	 * Has every connection of a client's engine switch to another of its server's Connection IDs, as a client may at any
	 * time. Must be called on the thread that runs the engine.
	 * @return how many did; a connection whose server has issued no spare ID yet does not
	 */
	public static int rotateConnectionIds (NativeQuicEngine engine) {
		return engine.rotateConnectionIds();
	}
}

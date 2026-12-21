package com.hirshi001.quicgdx.ngtcp2;

import com.badlogic.gdx.jnigen.loader.SharedLibraryLoader;

/** Loads the one shared library that holds ngtcp2, OpenSSL and the JNI glue for every class in this package. */
final class NativeLibrary {
	private NativeLibrary () {
	}

	/** Safe to call any number of times. */
	static void load () {
		new SharedLibraryLoader().load("quicgdx-ngtcp2");
	}
}

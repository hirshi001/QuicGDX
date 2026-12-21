package com.hirshi001.quicgdx.webtransport;

/**
 * WebTransport's error codes. An application's 32 bit codes for resetting streams are carried in a range of HTTP/3's much
 * larger space of codes, with gaps where HTTP/3 reserves values.
 */
final class WebTransportErrors {
	private WebTransportErrors () {
	}

	/** A stream arrived before its session and there was no room to keep it. */
	static final long BUFFERED_STREAM_REJECTED = 0x3994bd84L;
	/** A stream's session has ended. */
	static final long SESSION_GONE = 0x170d7b68L;

	static final long MAX_APPLICATION_CODE = 0xFFFFFFFFL;
	private static final long FIRST = 0x52e4a40fa8dbL;
	private static final long LAST = 0x52e5ac983162L;

	static long toHttp3 (long applicationCode) {
		return FIRST + applicationCode + applicationCode / 0x1e;
	}

	/** Returns the application's code, or 0 for an HTTP/3 code that does not carry one. */
	static long fromHttp3 (long http3Code) {
		if (http3Code < FIRST || http3Code > LAST || (http3Code - 0x21) % 0x1f == 0) return 0;
		long shifted = http3Code - FIRST;
		return shifted - shifted / 0x1f;
	}

	static void check (long applicationCode) {
		if (applicationCode < 0 || applicationCode > MAX_APPLICATION_CODE)
			throw new IllegalArgumentException("errorCode must be from 0 to 4294967295: " + applicationCode);
	}
}

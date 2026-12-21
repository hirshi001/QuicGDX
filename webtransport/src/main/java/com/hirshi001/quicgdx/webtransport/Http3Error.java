package com.hirshi001.quicgdx.webtransport;

/** The peer broke HTTP/3's rules in a way that ends the whole connection. Carries the error code to close it with. */
final class Http3Error extends RuntimeException {
	private static final long serialVersionUID = 1;

	static final long NO_ERROR = 0x100;
	static final long STREAM_CREATION_ERROR = 0x103;
	static final long CLOSED_CRITICAL_STREAM = 0x104;
	static final long FRAME_UNEXPECTED = 0x105;
	static final long FRAME_ERROR = 0x106;
	static final long EXCESSIVE_LOAD = 0x107;
	static final long ID_ERROR = 0x108;
	static final long SETTINGS_ERROR = 0x109;
	static final long MISSING_SETTINGS = 0x10a;
	static final long REQUEST_REJECTED = 0x10b;
	static final long MESSAGE_ERROR = 0x10e;
	static final long QPACK_DECOMPRESSION_FAILED = 0x200;

	final long code;

	Http3Error (long code, String message) {
		super(message, null, false, false);
		this.code = code;
	}
}

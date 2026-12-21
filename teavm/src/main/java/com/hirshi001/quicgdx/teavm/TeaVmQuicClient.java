package com.hirshi001.quicgdx.teavm;

import org.teavm.jso.JSBody;
import org.teavm.jso.JSByRef;
import org.teavm.jso.JSObject;

import com.hirshi001.quicgdx.web.WebQuicClient;
import com.hirshi001.quicgdx.web.WebTransportBridge;
import com.hirshi001.quicgdx.web.WebTransportScript;

/** The {@link com.hirshi001.quicgdx.QuicClient} for games compiled to JavaScript or WebAssembly GC with TeaVM. */
public final class TeaVmQuicClient extends WebQuicClient {
	@Override
	protected WebTransportBridge open (String url, String certificateHashes) {
		return new Bridge(create(WebTransportScript.SCRIPT, url, certificateHashes));
	}

	// The script is compiled once per page and kept on the window.
	@JSBody(params = {"script", "url", "hashes"}, script = "var make = window.__quicgdxWebTransport"
		+ " || (window.__quicgdxWebTransport = new Function(script)()); return make(url, hashes);")
	private static native JSObject create (String script, String url, String hashes);

	@JSBody(params = {"bridge"}, script = "return bridge.next();")
	private static native boolean next (JSObject bridge);

	@JSBody(params = {"bridge"}, script = "return bridge.type();")
	private static native int type (JSObject bridge);

	@JSBody(params = {"bridge"}, script = "return bridge.stream();")
	private static native int stream (JSObject bridge);

	@JSBody(params = {"bridge"}, script = "return bridge.code();")
	private static native double code (JSObject bridge);

	@JSBody(params = {"bridge"}, script = "return bridge.text();")
	private static native String text (JSObject bridge);

	@JSBody(params = {"bridge"}, script = "var data = bridge.data(); return data ? data.length : 0;")
	private static native int dataLength (JSObject bridge);

	// A Java byte array is an Int8Array underneath, which takes the unsigned bytes as the signed ones Java expects.
	@JSBody(params = {"bridge", "dest"}, script = "var data = bridge.data(); if (data) dest.set(data);")
	private static native void data (JSObject bridge, @JSByRef byte[] dest);

	@JSBody(params = {"bridge", "bidirectional"}, script = "return bridge.openStream(bidirectional);")
	private static native int openStream (JSObject bridge, boolean bidirectional);

	// The bytes are copied, as the browser may hold on to them after the caller reuses its array.
	@JSBody(params = {"bridge", "stream", "data", "offset", "length"}, script = "bridge.write(stream,"
		+ " new Uint8Array(data.buffer, data.byteOffset + offset, length).slice());")
	private static native void write (JSObject bridge, int stream, @JSByRef byte[] data, int offset, int length);

	@JSBody(params = {"bridge", "stream"}, script = "return bridge.buffered(stream);")
	private static native double buffered (JSObject bridge, int stream);

	@JSBody(params = {"bridge", "stream"}, script = "bridge.finish(stream);")
	private static native void finish (JSObject bridge, int stream);

	@JSBody(params = {"bridge", "stream", "code"}, script = "bridge.reset(stream, code);")
	private static native void reset (JSObject bridge, int stream, double code);

	@JSBody(params = {"bridge", "stream", "code"}, script = "bridge.stopReading(stream, code);")
	private static native void stopReading (JSObject bridge, int stream, double code);

	@JSBody(params = {"bridge", "stream"}, script = "bridge.forget(stream);")
	private static native void forget (JSObject bridge, int stream);

	@JSBody(params = {"bridge", "data", "offset", "length"}, script = "return bridge.sendDatagram("
		+ "new Uint8Array(data.buffer, data.byteOffset + offset, length).slice());")
	private static native boolean sendDatagram (JSObject bridge, @JSByRef byte[] data, int offset, int length);

	@JSBody(params = {"bridge"}, script = "return bridge.maxDatagramSize();")
	private static native int maxDatagramSize (JSObject bridge);

	@JSBody(params = {"bridge", "code", "reason"}, script = "bridge.close(code, reason);")
	private static native void close (JSObject bridge, double code, String reason);

	private static final class Bridge implements WebTransportBridge {
		private final JSObject js;

		Bridge (JSObject js) {
			this.js = js;
		}

		@Override
		public boolean next () {
			return TeaVmQuicClient.next(js);
		}

		@Override
		public int type () {
			return TeaVmQuicClient.type(js);
		}

		@Override
		public int stream () {
			return TeaVmQuicClient.stream(js);
		}

		@Override
		public double code () {
			return TeaVmQuicClient.code(js);
		}

		@Override
		public String text () {
			return TeaVmQuicClient.text(js);
		}

		@Override
		public int dataLength () {
			return TeaVmQuicClient.dataLength(js);
		}

		@Override
		public void data (byte[] dest) {
			TeaVmQuicClient.data(js, dest);
		}

		@Override
		public int openStream (boolean bidirectional) {
			return TeaVmQuicClient.openStream(js, bidirectional);
		}

		@Override
		public void write (int stream, byte[] data, int offset, int length) {
			TeaVmQuicClient.write(js, stream, data, offset, length);
		}

		@Override
		public double buffered (int stream) {
			return TeaVmQuicClient.buffered(js, stream);
		}

		@Override
		public void finish (int stream) {
			TeaVmQuicClient.finish(js, stream);
		}

		@Override
		public void reset (int stream, double errorCode) {
			TeaVmQuicClient.reset(js, stream, errorCode);
		}

		@Override
		public void stopReading (int stream, double errorCode) {
			TeaVmQuicClient.stopReading(js, stream, errorCode);
		}

		@Override
		public void forget (int stream) {
			TeaVmQuicClient.forget(js, stream);
		}

		@Override
		public boolean sendDatagram (byte[] data, int offset, int length) {
			return TeaVmQuicClient.sendDatagram(js, data, offset, length);
		}

		@Override
		public int maxDatagramSize () {
			return TeaVmQuicClient.maxDatagramSize(js);
		}

		@Override
		public void close (double errorCode, String reason) {
			TeaVmQuicClient.close(js, errorCode, reason);
		}
	}
}

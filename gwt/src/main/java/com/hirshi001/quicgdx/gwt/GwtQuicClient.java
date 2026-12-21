package com.hirshi001.quicgdx.gwt;

import com.google.gwt.core.client.JavaScriptObject;
import com.hirshi001.quicgdx.web.WebQuicClient;
import com.hirshi001.quicgdx.web.WebTransportBridge;
import com.hirshi001.quicgdx.web.WebTransportScript;

/** The {@link com.hirshi001.quicgdx.QuicClient} for games compiled to JavaScript with GWT, as libGDX's HTML backend does. */
public final class GwtQuicClient extends WebQuicClient {
	@Override
	protected WebTransportBridge open (String url, String certificateHashes) {
		return new Bridge(create(WebTransportScript.SCRIPT, url, certificateHashes));
	}

	// The script is compiled once per page and kept on the page's window, in which it also runs.
	private static native JavaScriptObject create (String script, String url, String hashes) /*-{
		var make = $wnd.__quicgdxWebTransport || ($wnd.__quicgdxWebTransport = new $wnd.Function(script)());
		return make(url, hashes);
	}-*/;

	private static native boolean next (JavaScriptObject bridge) /*-{
		return bridge.next();
	}-*/;

	private static native int type (JavaScriptObject bridge) /*-{
		return bridge.type();
	}-*/;

	private static native int stream (JavaScriptObject bridge) /*-{
		return bridge.stream();
	}-*/;

	private static native double code (JavaScriptObject bridge) /*-{
		return bridge.code();
	}-*/;

	private static native String text (JavaScriptObject bridge) /*-{
		return bridge.text();
	}-*/;

	private static native int dataLength (JavaScriptObject bridge) /*-{
		var data = bridge.data();
		return data ? data.length : 0;
	}-*/;

	// A Java byte array is, in compiled GWT code, a JavaScript array of numbers, which must each be a signed byte.
	private static native void data (JavaScriptObject bridge, byte[] dest) /*-{
		var data = bridge.data();
		if (!data) return;
		for (var i = 0; i < data.length; i++)
			dest[i] = (data[i] << 24) >> 24;
	}-*/;

	private static native JavaScriptObject copy (byte[] data, int offset, int length) /*-{
		var bytes = new $wnd.Uint8Array(length);
		for (var i = 0; i < length; i++)
			bytes[i] = data[offset + i];
		return bytes;
	}-*/;

	private static native int openStream (JavaScriptObject bridge, boolean bidirectional) /*-{
		return bridge.openStream(bidirectional);
	}-*/;

	private static native void write (JavaScriptObject bridge, int stream, JavaScriptObject bytes) /*-{
		bridge.write(stream, bytes);
	}-*/;

	private static native double buffered (JavaScriptObject bridge, int stream) /*-{
		return bridge.buffered(stream);
	}-*/;

	private static native void finish (JavaScriptObject bridge, int stream) /*-{
		bridge.finish(stream);
	}-*/;

	private static native void reset (JavaScriptObject bridge, int stream, double code) /*-{
		bridge.reset(stream, code);
	}-*/;

	private static native void stopReading (JavaScriptObject bridge, int stream, double code) /*-{
		bridge.stopReading(stream, code);
	}-*/;

	private static native void forget (JavaScriptObject bridge, int stream) /*-{
		bridge.forget(stream);
	}-*/;

	private static native boolean sendDatagram (JavaScriptObject bridge, JavaScriptObject bytes) /*-{
		return bridge.sendDatagram(bytes);
	}-*/;

	private static native int maxDatagramSize (JavaScriptObject bridge) /*-{
		return bridge.maxDatagramSize();
	}-*/;

	private static native void close (JavaScriptObject bridge, double code, String reason) /*-{
		bridge.close(code, reason);
	}-*/;

	private static final class Bridge implements WebTransportBridge {
		private final JavaScriptObject js;

		Bridge (JavaScriptObject js) {
			this.js = js;
		}

		@Override
		public boolean next () {
			return GwtQuicClient.next(js);
		}

		@Override
		public int type () {
			return GwtQuicClient.type(js);
		}

		@Override
		public int stream () {
			return GwtQuicClient.stream(js);
		}

		@Override
		public double code () {
			return GwtQuicClient.code(js);
		}

		@Override
		public String text () {
			return GwtQuicClient.text(js);
		}

		@Override
		public int dataLength () {
			return GwtQuicClient.dataLength(js);
		}

		@Override
		public void data (byte[] dest) {
			GwtQuicClient.data(js, dest);
		}

		@Override
		public int openStream (boolean bidirectional) {
			return GwtQuicClient.openStream(js, bidirectional);
		}

		@Override
		public void write (int stream, byte[] data, int offset, int length) {
			GwtQuicClient.write(js, stream, copy(data, offset, length));
		}

		@Override
		public double buffered (int stream) {
			return GwtQuicClient.buffered(js, stream);
		}

		@Override
		public void finish (int stream) {
			GwtQuicClient.finish(js, stream);
		}

		@Override
		public void reset (int stream, double errorCode) {
			GwtQuicClient.reset(js, stream, errorCode);
		}

		@Override
		public void stopReading (int stream, double errorCode) {
			GwtQuicClient.stopReading(js, stream, errorCode);
		}

		@Override
		public void forget (int stream) {
			GwtQuicClient.forget(js, stream);
		}

		@Override
		public boolean sendDatagram (byte[] data, int offset, int length) {
			return GwtQuicClient.sendDatagram(js, copy(data, offset, length));
		}

		@Override
		public int maxDatagramSize () {
			return GwtQuicClient.maxDatagramSize(js);
		}

		@Override
		public void close (double errorCode, String reason) {
			GwtQuicClient.close(js, errorCode, reason);
		}
	}
}

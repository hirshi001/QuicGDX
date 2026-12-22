package com.hirshi001.quicgdx.ngtcp2;

import java.nio.ByteBuffer;

/**
 * One QUIC connection, as a native object identified by a handle: ngtcp2's connection, its TLS session, the data queued on
 * its streams, and the calls back to Java. It does no I/O; packets go in through {@link #read} and come out of
 * {@link #write}.
 * <p>
 * Unless stated otherwise, methods returning a number return a negative {@link Ngtcp2} {@code ERR_*} code on failure. Times
 * are in nanoseconds on a clock that starts above zero and never goes backwards. Buffers must be direct.
 * <p>
 * Nothing here is thread safe: a connection, and the context it was created with, are used by one thread at a time.
 */
public final class NativeConnection {
	static {
		NativeLibrary.load();
		init();
	}

	private NativeConnection () {
	}

	// @off
	/*JNI
	#include "quicgdx_native.h"
	#include <stdlib.h>
	*/

	private static native void init (); /*
		qg_init(env);
	*/

	/** Creates the state an engine's connections share. Returns 0 on failure. */
	public static native long newContext (); /*
		return (jlong)qg_context_new(env);
	*/

	/** Frees a context, which must have no connections left. */
	public static native void freeContext (long context); /*
		qg_context_free(env, (QgContext*)context);
	*/

	/**
	 * Creates a connection to a server. Nothing is sent until {@link #write} is called.
	 *
	 * @param tls a client context from {@link NativeTls}
	 * @param host the name or IP address the server's certificate must be for
	 * @param alpn the application protocol to ask for
	 * @return the handle, or a negative error code
	 */
	public static native long newClient (long context, long tls, ConnectionCallbacks callbacks, String host, String alpn,
		long idleTimeoutNanos, long handshakeTimeoutNanos, long maxData, long maxStreamData, long maxStreamsBidi,
		long maxStreamsUni, long maxPacketSize, long now); /*
		QgConfig config = {(uint64_t)idleTimeoutNanos, (uint64_t)handshakeTimeoutNanos, (uint64_t)maxData,
			(uint64_t)maxStreamData, (uint64_t)maxStreamsBidi, (uint64_t)maxStreamsUni, (uint64_t)maxPacketSize};
		int error = 0;
		QgConn* conn = qg_conn_client_new(env, (QgContext*)context, (QgTls*)tls, callbacks, host, alpn, config,
			(uint64_t)now, &error);
		return conn != NULL ? (jlong)conn : (jlong)error;
	*/

	/**
	 * Creates a connection for a client whose first packet has just arrived. The packet must still be passed to
	 * {@link #read}.
	 *
	 * @param tls a server context from {@link NativeTls}
	 * @return the handle, or a negative error code if the packet cannot start a connection
	 */
	public static native long newServer (long context, long tls, ConnectionCallbacks callbacks, ByteBuffer packet, int offset,
		int length, long idleTimeoutNanos, long handshakeTimeoutNanos, long maxData, long maxStreamData,
		long maxStreamsBidi, long maxStreamsUni, long maxPacketSize, long now); /*
		QgConfig config = {(uint64_t)idleTimeoutNanos, (uint64_t)handshakeTimeoutNanos, (uint64_t)maxData,
			(uint64_t)maxStreamData, (uint64_t)maxStreamsBidi, (uint64_t)maxStreamsUni, (uint64_t)maxPacketSize};
		int error = 0;
		QgConn* conn = qg_conn_server_new(env, (QgContext*)context, (QgTls*)tls, callbacks,
			(const uint8_t*)packet + offset, (size_t)length, config, (uint64_t)now, &error);
		return conn != NULL ? (jlong)conn : (jlong)error;
	*/

	public static native void free (long conn); /*
		qg_conn_free(env, (QgConn*)conn);
	*/

	/**
	 * Makes a client connection accept only a server certificate whose SHA-256 hash is one of those given, in place of the
	 * usual checks.
	 *
	 * @param hashes {@code count} hashes of 32 bytes each, one after another
	 */
	public static native void pinCertificates (long conn, byte[] hashes, int count); /*
		qg_conn_pin_certificates((QgConn*)conn, (const uint8_t*)hashes, (size_t)count);
	*/

	/**
	 * Copies the Connection ID the connection starts out with into {@code dest}, which must hold at least
	 * {@link Ngtcp2#MAX_CIDLEN} bytes. Later ones are reported through {@link ConnectionCallbacks}.
	 *
	 * @return its length
	 */
	public static native int initialConnectionId (long conn, byte[] dest); /*
		return (jint)qg_conn_initial_scid((QgConn*)conn, (uint8_t*)dest);
	*/

	/**
	 * Processes one received datagram. {@link Ngtcp2#ERR_DRAINING} means the peer closed the connection, and
	 * {@link Ngtcp2#ERR_DROP_CONN} that it should be discarded silently; after any other error, {@link #writeErrorClose}
	 * tells the peer.
	 */
	public static native int read (long conn, ByteBuffer packet, int offset, int length, long now); /*
		return qg_conn_read(env, (QgConn*)conn, (const uint8_t*)packet + offset, (size_t)length, (uint64_t)now);
	*/

	/**
	 * Writes the next datagram to send into {@code dest}. Unless {@link #setSendPlan} says otherwise, the application's
	 * datagrams go first, then its streams in turn.
	 *
	 * @return its length, 0 if there is nothing to send now, or a negative error code
	 */
	public static native int write (long conn, ByteBuffer dest, int offset, int capacity, long now); /*
		return qg_conn_write(env, (QgConn*)conn, (uint8_t*)dest + offset, (size_t)capacity, (uint64_t)now);
	*/

	/** The most streams {@link #setSendPlan} takes. */
	public static final int MAX_SEND_PLAN = 8;

	/**
	 * Says what the next datagram {@link #write} puts together should hold: data from these streams, in this order, ahead
	 * of the application's datagrams, and no more than {@code limits[i]} bytes of each, or as much as fits where that is
	 * 0. Room left over goes to the other streams in turn, unless {@code hold} is set: then nothing else of the
	 * application's goes into it, and with no streams named, nothing of the application's at all. The plan is used once.
	 */
	public static native void setSendPlan (long conn, long[] streams, int[] limits, int count, boolean hold); /*
		qg_conn_set_send_plan((QgConn*)conn, (const int64_t*)streams, (const int32_t*)limits, (size_t)count, hold != 0);
	*/

	/** Set in the result of {@link #readyStreams} when a datagram of the application's is waiting to be sent. */
	public static final int READY_DATAGRAM = 0x10000;

	/** The part of the result of {@link #readyStreams} that is the number of streams: every bit below {@link #READY_DATAGRAM}. */
	public static final int READY_COUNT_MASK = READY_DATAGRAM - 1;

	/**
	 * Writes into {@code dest} the IDs of the streams that have something to send and are not held back by flow control,
	 * at most {@code capacity} of them, which must be below {@link #READY_DATAGRAM}, and into {@code unsent} how many
	 * bytes each has waiting.
	 * @return how many, in the bits of {@link #READY_COUNT_MASK}, with the {@link #READY_DATAGRAM} bit set if a datagram
	 *         is waiting too
	 */
	public static native int readyStreams (long conn, long[] dest, long[] unsent, int capacity); /*
		return qg_conn_ready_streams((QgConn*)conn, (int64_t*)dest, (int64_t*)unsent, (size_t)capacity);
	*/

	/** The time at which {@link #handleExpiry} must be called, or -1 (the largest unsigned value) if never. */
	public static native long expiry (long conn); /*
		return (jlong)qg_conn_expiry((QgConn*)conn);
	*/

	/**
	 * Runs the connection's timers. {@link Ngtcp2#ERR_IDLE_CLOSE} and {@link Ngtcp2#ERR_HANDSHAKE_TIMEOUT} mean the
	 * connection has timed out and should be discarded silently.
	 */
	public static native int handleExpiry (long conn, long now); /*
		return qg_conn_handle_expiry(env, (QgConn*)conn, (uint64_t)now);
	*/

	public static native boolean isHandshakeCompleted (long conn); /*
		return qg_conn_handshake_completed((QgConn*)conn);
	*/

	/** The application protocol (ALPN) the two sides agreed on, or null if the handshake has not got that far. */
	public static native String applicationProtocol (long conn); /*
		char name[256];
		if (!qg_conn_alpn((QgConn*)conn, name)) return NULL;
		return env->NewStringUTF(name);
	*/

	/**
	 * Client only: starts using another of the Connection IDs the server has issued, and retires the one in use. A
	 * client may do this at any time, whatever the server has said about migration. Here so that servers can be tested
	 * against clients that do.
	 * @return 0, a negative error code if the server has issued no spare ID yet, or if the handshake is not yet confirmed
	 */
	public static native int rotateConnectionId (long conn, long now); /*
		return qg_conn_rotate_dcid((QgConn*)conn, (uint64_t)now);
	*/

	/**
	 * Opens a stream.
	 *
	 * @return its ID, or {@link Ngtcp2#ERR_STREAM_ID_BLOCKED} if the peer does not allow another one yet
	 */
	public static native long openStream (long conn, boolean bidirectional); /*
		return qg_conn_open_stream((QgConn*)conn, bidirectional);
	*/

	/** Queues bytes on a stream. They are copied. */
	public static native int streamWrite (long conn, long streamId, byte[] data, int offset, int length); /*
		return qg_conn_stream_write((QgConn*)conn, streamId, (const uint8_t*)data + offset, (size_t)length);
	*/

	/** Marks the end of what will be written to a stream. */
	public static native int streamFinish (long conn, long streamId); /*
		return qg_conn_stream_finish((QgConn*)conn, streamId);
	*/

	public static native int streamReset (long conn, long streamId, long errorCode); /*
		return qg_conn_stream_reset((QgConn*)conn, streamId, (uint64_t)errorCode);
	*/

	public static native int streamStopReading (long conn, long streamId, long errorCode); /*
		return qg_conn_stream_stop_reading((QgConn*)conn, streamId, (uint64_t)errorCode);
	*/

	/** The number of bytes written to a stream that have not yet been put in a packet. */
	public static native long streamBuffered (long conn, long streamId); /*
		return qg_conn_stream_buffered((QgConn*)conn, streamId);
	*/

	/** The longest datagram that can currently be sent, or 0 if none can. */
	public static native int maxDatagramSize (long conn); /*
		return qg_conn_max_datagram_size((QgConn*)conn);
	*/

	/** Queues a datagram, which is copied. Returns false if it is too long or too many are already waiting. */
	public static native boolean sendDatagram (long conn, byte[] data, int offset, int length); /*
		return qg_conn_send_datagram((QgConn*)conn, (const uint8_t*)data + offset, (size_t)length);
	*/

	/**
	 * Writes the packet telling the peer that the application has closed the connection, after which the connection can only
	 * be freed.
	 *
	 * @return its length, or 0 if no such packet can be sent at this stage
	 */
	public static native int writeApplicationClose (long conn, ByteBuffer dest, int offset, int capacity, long errorCode,
		String reason, long now); /*
		return qg_conn_write_app_close((QgConn*)conn, (uint8_t*)dest + offset, (size_t)capacity, (uint64_t)errorCode, reason,
			(uint64_t)now);
	*/

	/**
	 * Writes the packet telling the peer about the failure that {@link #read}, {@link #write} or {@link #handleExpiry} last
	 * reported, after which the connection can only be freed.
	 *
	 * @return its length, or 0 if no such packet can be sent at this stage
	 */
	public static native int writeErrorClose (long conn, ByteBuffer dest, int offset, int capacity, long now); /*
		return qg_conn_write_error_close((QgConn*)conn, (uint8_t*)dest + offset, (size_t)capacity, (uint64_t)now);
	*/

	/**
	 * Once {@link #read} has returned {@link Ngtcp2#ERR_DRAINING}: whether it was the peer's application that closed the
	 * connection, as opposed to its QUIC or TLS implementation reporting an error.
	 */
	public static native boolean isPeerCloseApplication (long conn); /*
		bool application;
		uint64_t errorCode;
		qg_conn_peer_close((QgConn*)conn, &application, &errorCode);
		return application;
	*/

	/** Once {@link #read} has returned {@link Ngtcp2#ERR_DRAINING}: the error code the peer closed the connection with. */
	public static native long peerCloseErrorCode (long conn); /*
		bool application;
		uint64_t errorCode;
		qg_conn_peer_close((QgConn*)conn, &application, &errorCode);
		return (jlong)errorCode;
	*/

	/** Once {@link #read} has returned {@link Ngtcp2#ERR_DRAINING}: the reason the peer gave, which may be empty. */
	public static native String peerCloseReason (long conn); /*
		char* reason = qg_conn_peer_close_reason((QgConn*)conn);
		if (reason == NULL) return NULL;
		jstring result = env->NewStringUTF(reason);
		free(reason);
		return result;
	*/
}

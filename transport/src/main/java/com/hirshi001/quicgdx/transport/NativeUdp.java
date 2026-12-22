package com.hirshi001.quicgdx.transport;

import com.badlogic.gdx.jnigen.loader.SharedLibraryLoader;

import java.nio.ByteBuffer;

/**
 * Receives several UDP datagrams from a {@link java.nio.channels.DatagramChannel}'s socket with one call into native
 * code, and on Linux with one call into the kernel. The code is in this module's own native library, {@code quicgdx-transport}. The channel stays Java's to open, select on and close; only the
 * receiving is done here.
 * <p>
 * The caller must see to it that the channel is not closed while {@link #receive} runs: its file descriptor may be given
 * to something else the moment it is.
 */
public final class NativeUdp {
	/** How many bytes {@link #receive} writes about each datagram. */
	public static final int META_BYTES = 28;
	/** The most datagrams one {@link #receive} takes. */
	public static final int MAX_BATCH = 64;

	/** {@link #support()}: not on this system. */
	public static final int NONE = 0;
	/** {@link #support()}: one call into native code, but still one into the kernel for each datagram. */
	public static final int ONE_AT_A_TIME = 1;
	/** {@link #support()}: one call into the kernel for the whole batch. */
	public static final int BATCHED = 2;

	private static int support = -1;

	private NativeUdp () {
	}

	/**
	 * What this system offers, loading the native library to find out. {@link #NONE} if the library cannot be loaded, as
	 * on a platform it was not built for.
	 */
	public static synchronized int support () {
		if (support < 0) {
			try {
				new SharedLibraryLoader().load("quicgdx-transport");
				support = nativeSupport();
			} catch (Throwable ex) {
				support = NONE;
			}
		}
		return support;
	}

	// @off
	/*JNI
	#include "quicgdx_udp.h"
	*/

	private static native int nativeSupport (); /*
		return qg_udp_support();
	*/

	/**
	 * The file descriptor of a {@link java.nio.channels.DatagramChannel}'s socket.
	 * @return the descriptor, or a negative number if it cannot be found on this Java runtime
	 */
	public static native int fileDescriptor (Object channel); /*
		return qg_udp_fd(env, channel);
	*/

	/**
	 * Where a direct buffer's memory is, for {@link #receive}. The address holds for as long as the buffer is kept.
	 * @return the address, or 0 if the buffer is not direct
	 */
	public static native long address (ByteBuffer buffer); /*
		return (jlong)(intptr_t)buffer;
	*/

	/**
	 * Receives the datagrams that are waiting, without blocking, each into the memory one slot names. A datagram longer
	 * than its slot is cut short.
	 * <p>
	 * For each datagram, {@link #META_BYTES} bytes are written to {@code meta}, in the machine's byte order: its length
	 * (an int), 4 or 6 for the kind of address (a byte), a byte of nothing, the sender's port (a short), the sender's
	 * address (16 bytes, of which IPv4 uses the first four), and an IPv6 address's scope (an int).
	 * @param slots a direct buffer holding, for each datagram and in the machine's byte order, a long that is the
	 *           {@link #address} to write it to and a long that is how many bytes may be written there. The memory must
	 *           stay the caller's for the length of the call.
	 * @param count how many slots there are, at most {@link #MAX_BATCH}
	 * @param meta a direct buffer of at least {@code count * META_BYTES} bytes
	 * @return how many were received, 0 if none was waiting, or a negative number if the socket failed
	 */
	public static native int receive (int fd, ByteBuffer slots, int count, ByteBuffer meta); /*
		return qg_udp_recv_batch(fd, (const QgUdpSlot*)slots, count, (uint8_t*)meta);
	*/
}

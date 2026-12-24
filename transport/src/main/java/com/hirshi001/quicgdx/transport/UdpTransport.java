package com.hirshi001.quicgdx.transport;

import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;

import com.badlogic.gdx.utils.GdxRuntimeException;

/**
 * A {@link DatagramTransport} over one UDP socket, using only the JDK. Peers are {@link InetSocketAddress}es.
 * <p>
 * Neither sending nor receiving ever blocks. A thread that would rather sleep until a datagram arrives than poll for one
 * calls {@link #await}, or {@linkplain #register(Selector) registers} the socket with a selector of its own.
 * <p>
 * To open on any free port, as a client does, use {@code new InetSocketAddress(0)}; for a server's fixed port,
 * {@code new InetSocketAddress(port)}.
 */
public final class UdpTransport implements DatagramTransport {
	/** A power of two. */
	private static final int SENDER_CACHE = 256;

	private final DatagramChannel channel;
	/** What {@link #await} sleeps on, made the first time it is needed. */
	private volatile Selector waitSelector;
	/** A wakeup that came before there was anything to wake. */
	private volatile boolean woken;
	private volatile boolean disposed;

	/** The socket's file descriptor if batches are received by native code, or else -1. */
	private final int nativeFd;
	/** What native code says of each datagram in a batch. */
	private ByteBuffer meta;
	/** Where native code is to write each datagram of a batch: the address and size of each of {@link #slotBuffers}. */
	private ByteBuffer slots;
	/** The buffers {@link #slots} was last filled in for. Keeping them here also keeps their memory from being freed. */
	private final ByteBuffer[] slotBuffers = new ByteBuffer[NativeUdp.MAX_BATCH];
	/** Held while native code uses the descriptor and while the socket is closed, so that it is never used once closed. */
	private final Object closeLock = new Object();
	/** The senders seen lately, so that an address is not made anew for every datagram. */
	private final long[] senderHigh = new long[SENDER_CACHE], senderLow = new long[SENDER_CACHE];
	private final long[] senderRest = new long[SENDER_CACHE];
	private final InetSocketAddress[] senders = new InetSocketAddress[SENDER_CACHE];

	/**
	 * Opens a socket that is polled for what it receives.
	 *
	 * @throws GdxRuntimeException if the socket cannot be opened, such as when the port is already in use
	 */
	public UdpTransport (InetSocketAddress localAddress) {
		// Native code is worth a call only where it takes a whole batch from the system in one go.
		this(localAddress, NativeUdp.support() == NativeUdp.BATCHED);
	}

	/**
	 * Opens a socket, saying how {@link #receive(DatagramBatch)} is to receive.
	 * @param nativeReceive true to receive batches through native code wherever this system has any, even where that
	 *           saves no system calls; false to receive through Java alone. Where there is no native code, or it cannot
	 *           work with this Java runtime, Java is used whatever is asked: see {@link #receivesNatively()}.
	 * @throws GdxRuntimeException if the socket cannot be opened, such as when the port is already in use
	 */
	public UdpTransport (InetSocketAddress localAddress, boolean nativeReceive) {
		channel = open(localAddress);
		int fd = -1;
		if (nativeReceive && NativeUdp.support() != NativeUdp.NONE) {
			try {
				fd = NativeUdp.fileDescriptor(channel);
			} catch (Throwable ex) {
				fd = -1;
			}
		}
		nativeFd = fd;
		if (fd >= 0) {
			meta = ByteBuffer.allocateDirect(NativeUdp.MAX_BATCH * NativeUdp.META_BYTES).order(ByteOrder.nativeOrder());
			slots = ByteBuffer.allocateDirect(NativeUdp.MAX_BATCH * 16).order(ByteOrder.nativeOrder());
		}
	}

	/** Whether {@link #receive(DatagramBatch)} receives through native code. */
	public boolean receivesNatively () {
		return nativeFd >= 0;
	}

	private static DatagramChannel open (InetSocketAddress localAddress) {
		DatagramChannel channel = null;
		try {
			channel = DatagramChannel.open();
			// Sending must never block in any mode, and nor must polling.
			channel.configureBlocking(false);
			// DatagramChannel.bind is missing from older Android versions; the socket's is not.
			channel.socket().bind(localAddress);
			return channel;
		} catch (IOException ex) {
			closeQuietly(channel);
			throw new GdxRuntimeException("Could not open a UDP socket on " + localAddress, ex);
		}
	}

	/** The address the socket is bound to, which tells a transport opened on any free port which one it was given. */
	public InetSocketAddress localAddress () {
		return (InetSocketAddress)channel.socket().getLocalSocketAddress();
	}

	/**
	 * Registers the socket with a selector of the caller's, so that a thread can sleep until a datagram arrives rather than
	 * poll for one: {@code selector.select(timeout)} returns when one has, when the time is up, or when another thread
	 * calls {@code selector.wakeup()}. The transport is used as before; the selector only says when there is something to
	 * receive.
	 * <p>
	 * A selector goes on reporting the socket for as long as anything is waiting in it, so after each {@code select} clear
	 * {@code selector.selectedKeys()} and receive until nothing is left. The key is cancelled when the transport is
	 * disposed, or by {@link SelectionKey#cancel()}; the selector itself stays the caller's to close.
	 *
	 * @return the socket's key with that selector, interested in {@link SelectionKey#OP_READ}
	 * @throws IllegalStateException if the transport has been disposed
	 */
	public SelectionKey register (Selector selector) {
		return register(selector, null);
	}

	/** As {@link #register(Selector)}, with an object to find on the key again by {@link SelectionKey#attachment()}. */
	public SelectionKey register (Selector selector, Object attachment) {
		if (selector == null) throw new IllegalArgumentException("selector must not be null");
		try {
			return channel.register(selector, SelectionKey.OP_READ, attachment);
		} catch (ClosedChannelException ex) {
			throw new IllegalStateException("The transport has been disposed", ex);
		}
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * A datagram the system refuses, for instance because the destination is unreachable, is dropped like any other.
	 *
	 * @throws IllegalStateException if the transport has been disposed
	 */
	@Override
	public void send (SocketAddress to, ByteBuffer packet) {
		try {
			channel.send(packet, to);
		} catch (ClosedChannelException ex) {
			throw new IllegalStateException("The transport has been disposed", ex);
		} catch (IOException ex) {
			// The failure concerns this one destination, so to QUIC it is a lost packet. The socket remains usable.
		}
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * The wait is counted in milliseconds, and one shorter than that is not begun, so that nothing is slept through.
	 * Returns at once if the transport has been disposed.
	 */
	@Override
	public void await (long timeoutNanos) {
		try {
			Selector selector = waitSelector;
			if (selector == null) {
				if (disposed) return;
				selector = Selector.open();
				channel.register(selector, SelectionKey.OP_READ);
				waitSelector = selector;
				// dispose() may have missed a selector made this late.
				if (disposed) selector.close();
			}
			if (woken) {
				woken = false;
				selector.selectNow();
			} else {
				long millis = timeoutNanos / 1000000L;
				if (millis <= 0)
					selector.selectNow();
				else
					selector.select(millis);
				woken = false;
			}
			selector.selectedKeys().clear();
		} catch (IOException | RuntimeException disposedOrBroken) {
			// Whoever is waiting finds out from receive, which says what is wrong.
		}
	}

	@Override
	public void wakeup () {
		woken = true;
		Selector selector = waitSelector;
		if (selector != null) selector.wakeup();
	}

	/**
	 * {@inheritDoc}
	 *
	 * @throws IllegalStateException if the transport has been disposed
	 * @throws GdxRuntimeException if the socket fails
	 */
	@Override
	public SocketAddress receive (ByteBuffer packet) {
		return receiveNow(packet);
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * Plain Java cannot receive several datagrams in one system call, so through Java this makes one call per datagram.
	 * Where the transport {@linkplain #receivesNatively() receives natively} it is one call for the batch, of at most 64
	 * datagrams at a time, and the senders' addresses are kept and given again rather than made anew.
	 *
	 * @throws IllegalStateException if the transport has been disposed
	 * @throws GdxRuntimeException if the socket fails
	 */
	@Override
	public int receive (DatagramBatch batch) {
		if (nativeFd >= 0) {
			int count = receiveNatively(batch);
			if (count >= 0) return count;
		}
		int count = 0;
		while (count < batch.capacity()) {
			ByteBuffer packet = batch.packets[count];
			packet.clear();
			SocketAddress from = receiveNow(packet);
			if (from == null) break;
			packet.flip();
			batch.addresses[count++] = from;
		}
		batch.count = count;
		return count;
	}

	/** @return how many were received, or -1 if the batch is not one native code can fill */
	private int receiveNatively (DatagramBatch batch) {
		int slotCount = Math.min(batch.capacity(), NativeUdp.MAX_BATCH);
		for (int i = 0; i < slotCount; i++) {
			ByteBuffer packet = batch.packets[i];
			// Asked of native code once for a buffer, and after that only when the batch is another or has been changed.
			if (packet == slotBuffers[i]) continue;
			// A buffer that is not direct, which only a batch put together by hand has.
			if (!packet.isDirect() || packet.capacity() == 0) return -1;
			slots.putLong(i * 16, NativeUdp.address(packet));
			slots.putLong(i * 16 + 8, packet.capacity());
			slotBuffers[i] = packet;
		}
		int count;
		synchronized (closeLock) {
			if (disposed) throw new IllegalStateException("The transport has been disposed");
			count = NativeUdp.receive(nativeFd, slots, slotCount, meta);
		}
		if (count < 0) throw new GdxRuntimeException("Could not receive from the UDP socket");
		for (int i = 0; i < count; i++) {
			int at = i * NativeUdp.META_BYTES;
			ByteBuffer packet = batch.packets[i];
			packet.clear();
			packet.limit(meta.getInt(at));
			batch.addresses[i] = sender(at);
		}
		batch.count = count;
		return count;
	}

	/** Whether the 16 bytes at this place in {@link #meta} are an IPv4 address in IPv6 form: ten zeros, two 0xFF, the address. */
	private boolean isMapped (int at) {
		for (int i = 0; i < 10; i++)
			if (meta.get(at + i) != 0) return false;
		return meta.get(at + 10) == (byte)0xFF && meta.get(at + 11) == (byte)0xFF;
	}

	/** The sender that native code described at this place in {@link #meta}. */
	private InetSocketAddress sender (int at) {
		long high = meta.getLong(at + 8), low = meta.getLong(at + 16);
		// The kind of address, the port and the scope, which with the address itself say who it is.
		long rest = (long)meta.getInt(at + 4) << 32 | meta.getInt(at + 24) & 0xFFFFFFFFL;
		long hash = high ^ low ^ rest;
		// Folded and then multiplied, so that every bit of the port and address has a say in the top bits used.
		hash = (hash ^ hash >>> 29) * 0x9E3779B97F4A7C15L;
		int slot = (int)(hash >>> 56) & (SENDER_CACHE - 1);
		InetSocketAddress known = senders[slot];
		if (known != null && senderHigh[slot] == high && senderLow[slot] == low && senderRest[slot] == rest) return known;

		int family = meta.get(at + 4), port = meta.getShort(at + 6) & 0xFFFF, scope = meta.getInt(at + 24);
		// An IPv4 address arrives in IPv6 form (::ffff:a.b.c.d) on a socket open to both, which Java's sockets are. It is
		// given as the IPv4 address it is, as Java's own receiving gives it. Android's InetAddress does not do that itself.
		boolean mapped = family != 4 && isMapped(at + 8);
		int skip = mapped ? 12 : 0;
		byte[] bytes = new byte[family == 4 || mapped ? 4 : 16];
		for (int i = 0; i < bytes.length; i++)
			bytes[i] = meta.get(at + 8 + skip + i);
		InetSocketAddress made;
		try {
			InetAddress address = InetAddress.getByAddress(bytes);
			if (scope != 0 && address instanceof Inet6Address) address = Inet6Address.getByAddress(null, bytes, scope);
			made = new InetSocketAddress(address, port);
		} catch (UnknownHostException ex) {
			throw new GdxRuntimeException("Could not make out a datagram's sender", ex);
		}
		senderHigh[slot] = high;
		senderLow[slot] = low;
		senderRest[slot] = rest;
		senders[slot] = made;
		return made;
	}

	private SocketAddress receiveNow (ByteBuffer packet) {
		try {
			return channel.receive(packet);
		} catch (ClosedChannelException ex) {
			throw new IllegalStateException("The transport has been disposed", ex);
		} catch (IOException ex) {
			throw new GdxRuntimeException("Could not receive from the UDP socket", ex);
		}
	}

	/** Closes the socket, which takes it off any selector it was registered with. Does nothing if already disposed. */
	@Override
	public void dispose () {
		disposed = true;
		Selector selector = waitSelector;
		if (selector != null) {
			try {
				selector.close();
			} catch (IOException ignored) {
			}
		}
		// Not while native code is receiving: once closed, the descriptor's number may be given to something else.
		synchronized (closeLock) {
			closeQuietly(channel);
		}
	}

	private static void closeQuietly (DatagramChannel channel) {
		if (channel == null) return;
		try {
			channel.close();
		} catch (IOException ignored) {
		}
	}
}

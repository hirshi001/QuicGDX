package com.hirshi001.quicgdx.transport;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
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
	private final DatagramChannel channel;
	/** What {@link #await} sleeps on, made the first time it is needed. */
	private volatile Selector waitSelector;
	/** A wakeup that came before there was anything to wake. */
	private volatile boolean woken;
	private volatile boolean disposed;

	/**
	 * Opens a socket that is polled for what it receives.
	 *
	 * @throws GdxRuntimeException if the socket cannot be opened, such as when the port is already in use
	 */
	public UdpTransport (InetSocketAddress localAddress) {
		channel = open(localAddress);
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
	 * Plain Java cannot receive several datagrams in one system call, so this makes one call per datagram.
	 *
	 * @throws IllegalStateException if the transport has been disposed
	 * @throws GdxRuntimeException if the socket fails
	 */
	@Override
	public int receive (DatagramBatch batch) {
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
		closeQuietly(channel);
	}

	private static void closeQuietly (DatagramChannel channel) {
		if (channel == null) return;
		try {
			channel.close();
		} catch (IOException ignored) {
		}
	}
}

package com.hirshi001.quicgdx.transport;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.ClosedSelectorException;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;

import com.badlogic.gdx.utils.GdxRuntimeException;

/**
 * A {@link DatagramTransport} over one UDP socket, using only the JDK. Peers are {@link InetSocketAddress}es.
 * <p>
 * It receives in exactly one {@link ReceiveMode}, chosen by the constructor used. Calling a receive method that belongs to
 * another mode throws {@link IllegalStateException}. Sending works the same in every mode.
 * <p>
 * To open on any free port, as a client does, use {@code new InetSocketAddress(0)}; for a server's fixed port,
 * {@code new InetSocketAddress(port)}.
 */
public final class UdpTransport implements DatagramTransport {
	/** Longer than any UDP datagram, so the listener never sees one cut short. */
	private static final int MAX_DATAGRAM_SIZE = 65536;

	private final DatagramChannel channel;
	private final ReceiveMode receiveMode;
	private final Selector selector;

	/**
	 * Opens a socket that is polled for what it receives.
	 *
	 * @param receiveMode {@link ReceiveMode#SINGLE} or {@link ReceiveMode#BATCHED}
	 * @throws GdxRuntimeException if the socket cannot be opened, such as when the port is already in use
	 */
	public UdpTransport (InetSocketAddress localAddress, ReceiveMode receiveMode) {
		if (receiveMode == ReceiveMode.LISTENER)
			throw new IllegalArgumentException("Listener mode needs a listener: use the other constructor");
		this.receiveMode = receiveMode;
		channel = open(localAddress);
		selector = null;
	}

	/**
	 * Opens a socket in {@link ReceiveMode#LISTENER} mode, which passes what it receives to {@code listener} on a background
	 * thread of its own. The thread runs until the transport is disposed.
	 *
	 * @throws GdxRuntimeException if the socket cannot be opened, such as when the port is already in use
	 */
	public UdpTransport (InetSocketAddress localAddress, final DatagramListener listener) {
		if (listener == null) throw new IllegalArgumentException("listener must not be null");
		receiveMode = ReceiveMode.LISTENER;
		channel = open(localAddress);
		try {
			selector = Selector.open();
			channel.register(selector, SelectionKey.OP_READ);
		} catch (IOException ex) {
			dispose();
			throw new GdxRuntimeException("Could not listen on the UDP socket", ex);
		}
		Thread thread = new Thread("QuicGdx-UdpTransport-" + localAddress().getPort()) {
			@Override
			public void run () {
				deliverUntilDisposed(listener);
			}
		};
		thread.setDaemon(true);
		thread.start();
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

	public ReceiveMode receiveMode () {
		return receiveMode;
	}

	/** The address the socket is bound to, which tells a transport opened on any free port which one it was given. */
	public InetSocketAddress localAddress () {
		return (InetSocketAddress)channel.socket().getLocalSocketAddress();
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
	 *
	 * @throws IllegalStateException if the transport is not in {@link ReceiveMode#SINGLE} mode, or has been disposed
	 * @throws GdxRuntimeException if the socket fails
	 */
	@Override
	public SocketAddress receive (ByteBuffer packet) {
		requireMode(ReceiveMode.SINGLE);
		return receiveNow(packet);
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * Plain Java cannot receive several datagrams in one system call, so this makes one call per datagram.
	 *
	 * @throws IllegalStateException if the transport is not in {@link ReceiveMode#BATCHED} mode, or has been disposed
	 * @throws GdxRuntimeException if the socket fails
	 */
	@Override
	public int receive (DatagramBatch batch) {
		requireMode(ReceiveMode.BATCHED);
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

	private void requireMode (ReceiveMode required) {
		if (receiveMode != required)
			throw new IllegalStateException("This transport receives in " + receiveMode + " mode, not " + required);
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

	/** The body of the listener mode's thread: sleeps until the socket is readable, then empties it into the listener. */
	private void deliverUntilDisposed (DatagramListener listener) {
		ByteBuffer packet = ByteBuffer.allocateDirect(MAX_DATAGRAM_SIZE);
		try {
			while (true) {
				selector.select();
				selector.selectedKeys().clear();
				while (true) {
					packet.clear();
					SocketAddress from = channel.receive(packet);
					if (from == null) break;
					packet.flip();
					try {
						listener.onDatagram(from, packet);
					} catch (RuntimeException ex) {
						// One datagram the listener could not handle must not end delivery of the rest.
						Thread thread = Thread.currentThread();
						thread.getUncaughtExceptionHandler().uncaughtException(thread, ex);
					}
				}
			}
		} catch (IOException | ClosedSelectorException disposedOrBroken) {
			// dispose() closes the selector and the socket to stop this thread; a socket that fails ends it the same way.
		}
	}

	/** Closes the socket and, in listener mode, stops the background thread. Does nothing if already disposed. */
	@Override
	public void dispose () {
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

package com.hirshi001.quicgdx.transport;

import java.net.SocketAddress;
import java.nio.ByteBuffer;

import com.badlogic.gdx.utils.Disposable;

/**
 * Sends and receives datagrams, like a UDP socket that never blocks. An implementation might be a real UDP socket, a link to
 * another transport in the same process, or anything else that can carry packets.
 * <p>
 * Datagrams can be sent one at a time or as a {@link DatagramBatch}, and received the same two ways, without blocking:
 * {@link #receive(ByteBuffer)} takes one, and {@link #receive(DatagramBatch)} several, which by default simply repeats the
 * single call. A transport overrides it when it can do better, such as one system call for the whole batch.
 * <p>
 * It is unreliable by contract: a datagram may be lost, duplicated or reordered, and QUIC copes. A transport knows nothing
 * about QUIC or about what uses it. Its methods are called from one thread at a time.
 * <p>
 * Peers are identified by {@link SocketAddress}. Over UDP these are real addresses. Any other transport can use its own
 * subclass, provided it implements {@code equals} and {@code hashCode}.
 */
public interface DatagramTransport extends Disposable {
	/**
	 * Sends one datagram, the remaining bytes of {@code packet}, to a peer, without blocking. If it cannot be sent now it is
	 * dropped.
	 * <p>
	 * The buffer belongs to the caller and is only valid during this call, so an implementation that does not send immediately
	 * must copy it.
	 */
	void send (SocketAddress to, ByteBuffer packet);

	/**
	 * Receives one datagram into {@code packet}, if one has arrived, without blocking. Call it repeatedly until it returns null
	 * to take everything that is waiting.
	 * <p>
	 * A datagram longer than the buffer's remaining space is cut short and the rest discarded, so the buffer should be large
	 * enough for any datagram the transport can carry.
	 *
	 * @return the peer that sent the datagram, or null if none was waiting, in which case the buffer is unchanged
	 */
	SocketAddress receive (ByteBuffer packet);

	/**
	 * Sends the first {@link DatagramBatch#count} datagrams of a batch, without blocking. Those that cannot be sent now are
	 * dropped. The batch and its buffers belong to the caller, as for {@link #send(SocketAddress, ByteBuffer)}.
	 */
	default void send (DatagramBatch batch) {
		for (int i = 0; i < batch.count; i++)
			send(batch.addresses[i], batch.packets[i]);
	}

	/**
	 * Receives as many waiting datagrams as fit in a batch, without blocking. Whatever the batch held is overwritten: each
	 * slot used has its buffer ready to read and its address set, and {@link DatagramBatch#count} is set to the number
	 * received. A full batch means more may be waiting.
	 *
	 * @return the number of datagrams received, which is 0 if none were waiting
	 */
	default int receive (DatagramBatch batch) {
		int count = 0;
		while (count < batch.capacity()) {
			ByteBuffer packet = batch.packets[count];
			packet.clear();
			SocketAddress from = receive(packet);
			if (from == null) break;
			packet.flip();
			batch.addresses[count++] = from;
		}
		batch.count = count;
		return count;
	}

	/**
	 * Sleeps until a datagram may be there to {@linkplain #receive(ByteBuffer) receive}, until {@link #wakeup()} is
	 * called, or until the time is up, whichever is first. It may also return sooner for no reason, so the caller looks
	 * for itself what there is to do. Called on the thread that receives.
	 * <p>
	 * A transport that cannot tell when a datagram arrives need not implement this: what it gets instead waits a
	 * millisecond at most, which makes the caller poll.
	 * @param timeoutNanos the longest to wait; nothing is waited for if it is not above zero
	 */
	default void await (long timeoutNanos) {
		if (timeoutNanos > 0) java.util.concurrent.locks.LockSupport.parkNanos(this, Math.min(timeoutNanos, 1000000L));
	}

	/**
	 * Ends an {@link #await} that is under way, or else the next one as soon as it begins. From any thread, and the only
	 * method of a transport that may be called from one other than its own.
	 */
	default void wakeup () {
	}
}

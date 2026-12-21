package com.hirshi001.quicgdx.webtransport;

import com.hirshi001.quicgdx.engine.QuicEngine;

import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.function.BooleanSupplier;

import com.hirshi001.quicgdx.transport.DatagramTransport;

/**
 * A network that exists only in memory, with a clock that only moves when the test moves it. Engines attached to it exchange
 * datagrams without sockets or threads, and a test that waits thirty seconds for a timeout takes no real time. Everything
 * about a run is repeatable, including which packets are lost.
 */
final class TestNetwork {
	private static final long LATENCY_NANOS = 1_000_000;

	/** An address that is not an IP address, which engines must cope with. */
	static final class Address extends SocketAddress {
		private static final long serialVersionUID = 1;
		final String name;

		Address (String name) {
			this.name = name;
		}

		@Override
		public boolean equals (Object obj) {
			return obj instanceof Address && ((Address)obj).name.equals(name);
		}

		@Override
		public int hashCode () {
			return name.hashCode();
		}

		@Override
		public String toString () {
			return name;
		}
	}

	/** One engine's attachment to the network. */
	final class Endpoint implements DatagramTransport {
		final Address address;
		final QuicEngine engine;
		private final ArrayDeque<SocketAddress> senders = new ArrayDeque<>();
		private final ArrayDeque<byte[]> inbox = new ArrayDeque<>();
		/** Every datagram this endpoint has sent, for tests that inspect them. */
		final List<byte[]> sent = new ArrayList<>();

		Endpoint (String name, QuicEngine engine) {
			this.address = new Address(name);
			this.engine = engine;
		}

		@Override
		public void send (SocketAddress to, ByteBuffer packet) {
			byte[] copy = new byte[packet.remaining()];
			packet.get(copy);
			sent.add(copy);
			Endpoint destination = endpoints.get(to);
			if (destination == null || blackhole || random.nextDouble() < lossRate) return;
			destination.senders.add(address);
			destination.inbox.add(copy);
		}

		@Override
		public SocketAddress receive (ByteBuffer packet) {
			if (inbox.isEmpty()) return null;
			packet.put(inbox.remove());
			return senders.remove();
		}

		@Override
		public void dispose () {
		}
	}

	private final HashMap<SocketAddress, Endpoint> endpoints = new HashMap<>();
	private final Random random = new Random(1234);
	private final ByteBuffer buffer = ByteBuffer.allocateDirect(65536);
	/** Deliberately far from zero and negative, as {@link System#nanoTime()} is allowed to be. */
	long now = -5_000_000_000_000L;
	/** The fraction of datagrams that vanish. */
	double lossRate;
	/** Whether every datagram vanishes. */
	boolean blackhole;
	/** The clock is never moved past this, so that waiting a while does not leap to some far-off timer. */
	private long clockLimit = Long.MAX_VALUE;

	Endpoint attach (String name, QuicEngine engine) {
		Endpoint endpoint = new Endpoint(name, engine);
		endpoints.put(endpoint.address, endpoint);
		return endpoint;
	}

	/**
	 * Runs every engine until the condition holds, moving the clock forward to each next timer when no datagram is in flight.
	 *
	 * @return false if the condition still does not hold after {@code limitSeconds} of the network's time, or once nothing
	 *         further can happen
	 */
	boolean runUntil (BooleanSupplier condition, int limitSeconds) {
		long deadline = now + limitSeconds * 1_000_000_000L;
		while (!condition.getAsBoolean()) {
			if (now > deadline) return false;
			long nextTimer = Long.MAX_VALUE;
			for (Endpoint endpoint : endpoints.values()) {
				SocketAddress from;
				while ((from = endpoint.receive((ByteBuffer)buffer.clear())) != null) {
					buffer.flip();
					endpoint.engine.receive(from, buffer, now);
				}
				nextTimer = Math.min(nextTimer, endpoint.engine.advance(now, endpoint));
			}
			boolean inFlight = false;
			for (Endpoint endpoint : endpoints.values())
				inFlight |= !endpoint.inbox.isEmpty();
			if (inFlight) {
				now += LATENCY_NANOS;
			} else if (nextTimer == Long.MAX_VALUE) {
				return condition.getAsBoolean();
			} else {
				now = Math.min(Math.max(now + 1, nextTimer), clockLimit);
			}
		}
		return true;
	}

	/** Runs for a while with no particular outcome in mind, to let anything that is going to happen, happen. */
	void settle () {
		long end = now + 200_000_000L;
		clockLimit = end;
		runUntil( () -> now >= end, 1);
		clockLimit = Long.MAX_VALUE;
	}
}

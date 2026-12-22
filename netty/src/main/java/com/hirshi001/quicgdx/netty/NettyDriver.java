package com.hirshi001.quicgdx.netty;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.socket.DatagramPacket;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.concurrent.ScheduledFuture;

import com.hirshi001.quicgdx.transport.DatagramTransport;

/**
 * Joins a server or client to a Netty datagram channel. To the channel it is a handler; to the server or client it is the
 * transport. It calls their {@code update()} whenever there is reason to: when datagrams have arrived, when the time they
 * asked for comes, and when they say they have been given work. Everything happens on the channel's event loop.
 */
final class NettyDriver extends ChannelInboundHandlerAdapter implements DatagramTransport {
	private final ArrayDeque<DatagramPacket> arrived = new ArrayDeque<>();
	private ChannelHandlerContext context;
	private Runnable update;
	private LongSupplier nextUpdateNanos;

	/** Datagrams that arrive before this is set are dropped. */
	private boolean running;
	private boolean updating;
	private boolean updateQueued;
	private ScheduledFuture<?> timer;
	private long timerNanos;

	/** Says what to drive. Called before the channel exists. */
	void drive (Runnable update, LongSupplier nextUpdateNanos) {
		this.update = update;
		this.nextUpdateNanos = nextUpdateNanos;
	}

	/** Called on the event loop. */
	void setRunning (boolean running) {
		this.running = running;
		if (running) {
			update();
		} else {
			if (timer != null) timer.cancel(false);
			timer = null;
			for (DatagramPacket packet; (packet = arrived.poll()) != null;)
				packet.release();
		}
	}

	/** The wake listener: there is work that no datagram or timer will announce. Called on the event loop. */
	void wake () {
		if (!running || updating || updateQueued) return;
		updateQueued = true;
		context.executor().execute(this::update);
	}

	private void update () {
		updateQueued = false;
		if (!running || updating) return;
		updating = true;
		try {
			update.run();
		} catch (RuntimeException ex) {
			// What a listener threw. The channel's pipeline is where Netty users look for failures.
			context.fireExceptionCaught(ex);
		} finally {
			updating = false;
			context.flush();
		}
		if (!running) return;
		long at = nextUpdateNanos.getAsLong();
		if (timer != null && (at != timerNanos || timer.isDone())) {
			timer.cancel(false);
			timer = null;
		}
		if (at != Long.MAX_VALUE && timer == null) {
			timerNanos = at;
			timer = context.executor().schedule(this::update, Math.max(0, at - System.nanoTime()), TimeUnit.NANOSECONDS);
		}
	}

	/** Sends what a last update, made by the owner itself while shutting down, wrote. Called on the event loop. */
	void flush () {
		context.flush();
	}

	// --- Handler ---

	@Override
	public void handlerAdded (ChannelHandlerContext context) {
		this.context = context;
	}

	@Override
	public void channelRead (ChannelHandlerContext context, Object message) {
		if (running && message instanceof DatagramPacket)
			arrived.add((DatagramPacket)message);
		else
			ReferenceCountUtil.release(message);
	}

	@Override
	public void channelReadComplete (ChannelHandlerContext context) {
		update();
	}

	@Override
	public void channelInactive (ChannelHandlerContext context) {
		setRunning(false);
		context.fireChannelInactive();
	}

	// --- Transport ---

	@Override
	public void send (SocketAddress to, ByteBuffer packet) {
		ByteBuf copy = context.alloc().ioBuffer(packet.remaining());
		copy.writeBytes(packet);
		// Flushed once the update is over, so that Netty can send what it wrote together.
		context.write(new DatagramPacket(copy, (InetSocketAddress)to), context.voidPromise());
	}

	@Override
	public SocketAddress receive (ByteBuffer packet) {
		DatagramPacket next = arrived.poll();
		if (next == null) return null;
		try {
			ByteBuf content = next.content();
			int length = Math.min(content.readableBytes(), packet.remaining());
			ByteBuffer view = packet.duplicate();
			view.limit(view.position() + length);
			content.getBytes(content.readerIndex(), view);
			packet.position(packet.position() + length);
			return next.sender();
		} finally {
			next.release();
		}
	}

	@Override
	public void dispose () {
	}
}

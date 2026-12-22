package com.hirshi001.quicgdx.netty;

import java.util.concurrent.Callable;
import java.net.SocketAddress;

import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandler;
import io.netty.channel.EventLoop;

import com.badlogic.gdx.utils.GdxRuntimeException;

/** Getting onto an event loop and waiting for the result, from wherever the caller happens to be. */
final class Netty {
	private Netty () {
	}

	/** Binds a channel with one handler, and waits for it. */
	static Channel bind (Bootstrap bootstrap, ChannelHandler handler, SocketAddress address) {
		ChannelFuture bound = bootstrap.clone().handler(handler).bind(address).awaitUninterruptibly();
		if (!bound.isSuccess()) throw new GdxRuntimeException("Could not open a UDP socket on " + address, bound.cause());
		return bound.channel();
	}

	static void run (EventLoop loop, Runnable task) {
		call(loop, () -> {
			task.run();
			return null;
		});
	}

	static <T> T call (EventLoop loop, Callable<T> task) {
		try {
			if (loop.inEventLoop()) return task.call();
			// What the task throws is thrown here, as itself.
			return loop.submit(task).syncUninterruptibly().getNow();
		} catch (RuntimeException | Error ex) {
			throw ex;
		} catch (Exception ex) {
			throw new IllegalStateException(ex);
		}
	}
}

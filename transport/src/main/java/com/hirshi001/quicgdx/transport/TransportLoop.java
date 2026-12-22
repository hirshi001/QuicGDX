package com.hirshi001.quicgdx.transport;

import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * A thread that runs something which lives on a {@link DatagramTransport}, and sleeps in between: until a datagram
 * arrives, until the time the thing itself names, or until it is given a task. It knows nothing about what it runs.
 */
public final class TransportLoop {
	/** Says when the thing being run next has something to do even if no datagram arrives. */
	public interface Timer {
		/** A time as {@link System#nanoTime()} would give it, or {@link Long#MAX_VALUE} for never. */
		long nextNanos ();
	}

	private final DatagramTransport transport;
	private final Runnable update;
	private final Timer timer;
	private final Runnable whenStopped;
	private final Thread thread;
	private final ConcurrentLinkedQueue<Runnable> tasks = new ConcurrentLinkedQueue<>();
	private volatile boolean stopping;

	/**
	 * @param update run each time round: after a datagram may have arrived, when the timer's time has come, and after
	 *           tasks
	 * @param whenStopped run on the loop's thread as the last thing it does, for what must be finished off there. May be
	 *           null.
	 * @param daemon whether the thread lets the program end while it is still running
	 */
	public TransportLoop (String name, DatagramTransport transport, Runnable update, Timer timer, Runnable whenStopped,
		boolean daemon) {
		this.whenStopped = whenStopped;
		this.transport = transport;
		this.update = update;
		this.timer = timer;
		thread = new Thread(this::run, name);
		thread.setDaemon(daemon);
	}

	public void start () {
		thread.start();
	}

	/** Whether the caller is on the loop's thread. */
	public boolean inLoop () {
		return Thread.currentThread() == thread;
	}

	public Thread thread () {
		return thread;
	}

	/**
	 * Runs a task on the loop's thread, soon, and ahead of the next update. From any thread.
	 * @return false if the loop has been stopped, when the task is not run
	 */
	public boolean execute (Runnable task) {
		if (task == null) throw new IllegalArgumentException("task must not be null");
		if (stopping) return false;
		tasks.add(task);
		transport.wakeup();
		return true;
	}

	/** Gets the loop up if it is asleep, to update once more. From any thread. */
	public void wakeup () {
		transport.wakeup();
	}

	private void run () {
		try {
			loop();
		} finally {
			tasks.clear();
			if (whenStopped != null) whenStopped.run();
		}
	}

	private void loop () {
		while (!stopping) {
			// What a task or a listener throws must not end the loop and everything on it, nor keep the update that
			// follows the tasks from sending what they wrote.
			for (Runnable task; (task = tasks.poll()) != null;) {
				try {
					task.run();
				} catch (RuntimeException ex) {
					thread.getUncaughtExceptionHandler().uncaughtException(thread, ex);
				}
			}
			try {
				update.run();
			} catch (RuntimeException ex) {
				thread.getUncaughtExceptionHandler().uncaughtException(thread, ex);
			}
			if (stopping || !tasks.isEmpty()) continue;
			long next = timer.nextNanos();
			long wait = next == Long.MAX_VALUE ? Long.MAX_VALUE : next - System.nanoTime();
			// A datagram, a task or a wakeup that comes from here on ends the wait, or keeps it from beginning.
			if (wait > 0) transport.await(wait);
		}
	}

	/**
	 * Tells the loop to end, without waiting for it to. From any thread, the loop's own included, where the loop ends once
	 * what it is in the middle of is done. Tasks not yet run are dropped.
	 */
	public void stopSoon () {
		stopping = true;
		transport.wakeup();
	}

	/**
	 * Ends the loop and waits for its thread to finish. Tasks not yet run are dropped.
	 * @throws IllegalStateException if called on the loop's own thread, which cannot wait for itself
	 */
	public void stop () {
		if (inLoop()) throw new IllegalStateException("The loop cannot be stopped from its own thread");
		stopSoon();
		boolean interrupted = false;
		while (thread.isAlive()) {
			try {
				thread.join();
			} catch (InterruptedException ex) {
				interrupted = true;
			}
		}
		if (interrupted) Thread.currentThread().interrupt();
	}
}

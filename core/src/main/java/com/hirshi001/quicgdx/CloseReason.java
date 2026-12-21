package com.hirshi001.quicgdx;

/** Why a {@link QuicConnection} ended. */
public final class CloseReason {
	public enum Kind {
		/** One side's application closed the connection with {@link QuicConnection#close}. */
		APPLICATION,
		/** Nothing was heard from the peer for too long. */
		TIMEOUT,
		/** The connection could not be established: the peer was unreachable, or refused, or failed certificate checks. */
		CONNECT_FAILED,
		/** The connection broke after it was established, through a protocol or network error. */
		ERROR
	}

	public final Kind kind;
	/** Whether the peer ended the connection. If not, this side did. */
	public final boolean byPeer;
	/** For {@link Kind#APPLICATION}, the code passed to {@link QuicConnection#close}. Otherwise a protocol error code. */
	public final int errorCode;
	/** A description, which for {@link Kind#APPLICATION} is the reason passed to {@link QuicConnection#close}. Never null. */
	public final String message;

	public CloseReason (Kind kind, boolean byPeer, int errorCode, String message) {
		this.kind = kind;
		this.byPeer = byPeer;
		this.errorCode = errorCode;
		this.message = message == null ? "" : message;
	}

	@Override
	public String toString () {
		return kind + (byPeer ? " by peer" : "") + " (" + errorCode + ")" + (message.isEmpty() ? "" : ": " + message);
	}
}

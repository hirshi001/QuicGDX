package com.hirshi001.quicgdx.webtransport;

import java.io.ByteArrayOutputStream;

/** Bytes that have arrived on a stream and are waiting until enough of them are there to make sense of. */
final class ByteQueue {
	private byte[] data = new byte[64];
	private int start, end;
	/** The length in bytes of the integer {@link #peekVarint} last returned. */
	int varintLength;

	void add (byte[] source, int offset, int length) {
		if (data.length - end < length) {
			int size = end - start;
			byte[] target = size + length > data.length ? new byte[Math.max(size + length, data.length * 2)] : data;
			System.arraycopy(data, start, target, 0, size);
			data = target;
			start = 0;
			end = size;
		}
		System.arraycopy(source, offset, data, end, length);
		end += length;
	}

	int size () {
		return end - start;
	}

	/**
	 * Reads one of QUIC's variable-length integers without removing it.
	 *
	 * @param offset where it starts, counted from the first byte in the queue
	 * @return the integer, or -1 if it has not all arrived
	 */
	long peekVarint (int offset) {
		if (size() <= offset) return -1;
		int first = data[start + offset] & 0xFF;
		int length = 1 << (first >> 6);
		if (size() < offset + length) return -1;
		long value = first & 0x3F;
		for (int i = 1; i < length; i++)
			value = (value << 8) | (data[start + offset + i] & 0xFF);
		varintLength = length;
		return value;
	}

	void skip (int count) {
		start += count;
		if (start == end) start = end = 0;
	}

	byte[] take (int count) {
		byte[] taken = new byte[count];
		System.arraycopy(data, start, taken, 0, count);
		skip(count);
		return taken;
	}

	static void putVarint (ByteArrayOutputStream out, long value) {
		int length = varintSize(value);
		for (int i = length - 1; i >= 0; i--) {
			int b = (int)(value >>> (8 * i)) & 0xFF;
			if (i == length - 1) b |= (length == 1 ? 0 : length == 2 ? 0x40 : length == 4 ? 0x80 : 0xC0);
			out.write(b);
		}
	}

	static int varintSize (long value) {
		return value < 0x40 ? 1 : value < 0x4000 ? 2 : value < 0x40000000L ? 4 : 8;
	}
}

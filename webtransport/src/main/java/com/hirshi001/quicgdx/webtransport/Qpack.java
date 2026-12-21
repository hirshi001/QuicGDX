package com.hirshi001.quicgdx.webtransport;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Just enough of QPACK (RFC 9204), HTTP/3's header compression, to exchange the one request and response that open a
 * WebTransport session. The dynamic table is not supported, which a peer is told by the table capacity setting being left at
 * zero; a header block that refers to it anyway is an error.
 */
final class Qpack {
	private Qpack () {
	}

	/** The static table of RFC 9204, Appendix A: name, value. */
	private static final String[][] STATIC = {
		{":authority", ""},
		{":path", "/"},
		{"age", "0"},
		{"content-disposition", ""},
		{"content-length", "0"},
		{"cookie", ""},
		{"date", ""},
		{"etag", ""},
		{"if-modified-since", ""},
		{"if-none-match", ""},
		{"last-modified", ""},
		{"link", ""},
		{"location", ""},
		{"referer", ""},
		{"set-cookie", ""},
		{":method", "CONNECT"},
		{":method", "DELETE"},
		{":method", "GET"},
		{":method", "HEAD"},
		{":method", "OPTIONS"},
		{":method", "POST"},
		{":method", "PUT"},
		{":scheme", "http"},
		{":scheme", "https"},
		{":status", "103"},
		{":status", "200"},
		{":status", "304"},
		{":status", "404"},
		{":status", "503"},
		{"accept", "*/*"},
		{"accept", "application/dns-message"},
		{"accept-encoding", "gzip, deflate, br"},
		{"accept-ranges", "bytes"},
		{"access-control-allow-headers", "cache-control"},
		{"access-control-allow-headers", "content-type"},
		{"access-control-allow-origin", "*"},
		{"cache-control", "max-age=0"},
		{"cache-control", "max-age=2592000"},
		{"cache-control", "max-age=604800"},
		{"cache-control", "no-cache"},
		{"cache-control", "no-store"},
		{"cache-control", "public, max-age=31536000"},
		{"content-encoding", "br"},
		{"content-encoding", "gzip"},
		{"content-type", "application/dns-message"},
		{"content-type", "application/javascript"},
		{"content-type", "application/json"},
		{"content-type", "application/x-www-form-urlencoded"},
		{"content-type", "image/gif"},
		{"content-type", "image/jpeg"},
		{"content-type", "image/png"},
		{"content-type", "text/css"},
		{"content-type", "text/html; charset=utf-8"},
		{"content-type", "text/plain"},
		{"content-type", "text/plain;charset=utf-8"},
		{"range", "bytes=0-"},
		{"strict-transport-security", "max-age=31536000"},
		{"strict-transport-security", "max-age=31536000; includesubdomains"},
		{"strict-transport-security", "max-age=31536000; includesubdomains; preload"},
		{"vary", "accept-encoding"},
		{"vary", "origin"},
		{"x-content-type-options", "nosniff"},
		{"x-xss-protection", "1; mode=block"},
		{":status", "100"},
		{":status", "204"},
		{":status", "206"},
		{":status", "302"},
		{":status", "400"},
		{":status", "403"},
		{":status", "421"},
		{":status", "425"},
		{":status", "500"},
		{"accept-language", ""},
		{"access-control-allow-credentials", "FALSE"},
		{"access-control-allow-credentials", "TRUE"},
		{"access-control-allow-headers", "*"},
		{"access-control-allow-methods", "get"},
		{"access-control-allow-methods", "get, post, options"},
		{"access-control-allow-methods", "options"},
		{"access-control-expose-headers", "content-length"},
		{"access-control-request-headers", "content-type"},
		{"access-control-request-method", "get"},
		{"access-control-request-method", "post"},
		{"alt-svc", "clear"},
		{"authorization", ""},
		{"content-security-policy", "script-src 'none'; object-src 'none'; base-uri 'none'"},
		{"early-data", "1"},
		{"expect-ct", ""},
		{"forwarded", ""},
		{"if-range", ""},
		{"origin", ""},
		{"purpose", "prefetch"},
		{"server", ""},
		{"timing-allow-origin", "*"},
		{"upgrade-insecure-requests", "1"},
		{"user-agent", ""},
		{"x-forwarded-for", ""},
		{"x-frame-options", "deny"},
		{"x-frame-options", "sameorigin"},
	};

	/** The Huffman code of RFC 7541, Appendix B: the code of each byte value, then of the end-of-string symbol. */
	private static final int[] HUFFMAN_CODES = {
		0x1ff8, 0x7fffd8, 0xfffffe2, 0xfffffe3, 0xfffffe4, 0xfffffe5, 0xfffffe6, 0xfffffe7,
		0xfffffe8, 0xffffea, 0x3ffffffc, 0xfffffe9, 0xfffffea, 0x3ffffffd, 0xfffffeb, 0xfffffec,
		0xfffffed, 0xfffffee, 0xfffffef, 0xffffff0, 0xffffff1, 0xffffff2, 0x3ffffffe, 0xffffff3,
		0xffffff4, 0xffffff5, 0xffffff6, 0xffffff7, 0xffffff8, 0xffffff9, 0xffffffa, 0xffffffb,
		0x14, 0x3f8, 0x3f9, 0xffa, 0x1ff9, 0x15, 0xf8, 0x7fa,
		0x3fa, 0x3fb, 0xf9, 0x7fb, 0xfa, 0x16, 0x17, 0x18,
		0x0, 0x1, 0x2, 0x19, 0x1a, 0x1b, 0x1c, 0x1d,
		0x1e, 0x1f, 0x5c, 0xfb, 0x7ffc, 0x20, 0xffb, 0x3fc,
		0x1ffa, 0x21, 0x5d, 0x5e, 0x5f, 0x60, 0x61, 0x62,
		0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69, 0x6a,
		0x6b, 0x6c, 0x6d, 0x6e, 0x6f, 0x70, 0x71, 0x72,
		0xfc, 0x73, 0xfd, 0x1ffb, 0x7fff0, 0x1ffc, 0x3ffc, 0x22,
		0x7ffd, 0x3, 0x23, 0x4, 0x24, 0x5, 0x25, 0x26,
		0x27, 0x6, 0x74, 0x75, 0x28, 0x29, 0x2a, 0x7,
		0x2b, 0x76, 0x2c, 0x8, 0x9, 0x2d, 0x77, 0x78,
		0x79, 0x7a, 0x7b, 0x7ffe, 0x7fc, 0x3ffd, 0x1ffd, 0xffffffc,
		0xfffe6, 0x3fffd2, 0xfffe7, 0xfffe8, 0x3fffd3, 0x3fffd4, 0x3fffd5, 0x7fffd9,
		0x3fffd6, 0x7fffda, 0x7fffdb, 0x7fffdc, 0x7fffdd, 0x7fffde, 0xffffeb, 0x7fffdf,
		0xffffec, 0xffffed, 0x3fffd7, 0x7fffe0, 0xffffee, 0x7fffe1, 0x7fffe2, 0x7fffe3,
		0x7fffe4, 0x1fffdc, 0x3fffd8, 0x7fffe5, 0x3fffd9, 0x7fffe6, 0x7fffe7, 0xffffef,
		0x3fffda, 0x1fffdd, 0xfffe9, 0x3fffdb, 0x3fffdc, 0x7fffe8, 0x7fffe9, 0x1fffde,
		0x7fffea, 0x3fffdd, 0x3fffde, 0xfffff0, 0x1fffdf, 0x3fffdf, 0x7fffeb, 0x7fffec,
		0x1fffe0, 0x1fffe1, 0x3fffe0, 0x1fffe2, 0x7fffed, 0x3fffe1, 0x7fffee, 0x7fffef,
		0xfffea, 0x3fffe2, 0x3fffe3, 0x3fffe4, 0x7ffff0, 0x3fffe5, 0x3fffe6, 0x7ffff1,
		0x3ffffe0, 0x3ffffe1, 0xfffeb, 0x7fff1, 0x3fffe7, 0x7ffff2, 0x3fffe8, 0x1ffffec,
		0x3ffffe2, 0x3ffffe3, 0x3ffffe4, 0x7ffffde, 0x7ffffdf, 0x3ffffe5, 0xfffff1, 0x1ffffed,
		0x7fff2, 0x1fffe3, 0x3ffffe6, 0x7ffffe0, 0x7ffffe1, 0x3ffffe7, 0x7ffffe2, 0xfffff2,
		0x1fffe4, 0x1fffe5, 0x3ffffe8, 0x3ffffe9, 0xffffffd, 0x7ffffe3, 0x7ffffe4, 0x7ffffe5,
		0xfffec, 0xfffff3, 0xfffed, 0x1fffe6, 0x3fffe9, 0x1fffe7, 0x1fffe8, 0x7ffff3,
		0x3fffea, 0x3fffeb, 0x1ffffee, 0x1ffffef, 0xfffff4, 0xfffff5, 0x3ffffea, 0x7ffff4,
		0x3ffffeb, 0x7ffffe6, 0x3ffffec, 0x3ffffed, 0x7ffffe7, 0x7ffffe8, 0x7ffffe9, 0x7ffffea,
		0x7ffffeb, 0xffffffe, 0x7ffffec, 0x7ffffed, 0x7ffffee, 0x7ffffef, 0x7fffff0, 0x3ffffee,
		0x3fffffff,
	};
	private static final byte[] HUFFMAN_LENGTHS = {
		13, 23, 28, 28, 28, 28, 28, 28, 28, 24, 30, 28, 28, 30, 28, 28, 28, 28, 28, 28, 28, 28, 30, 28,
		28, 28, 28, 28, 28, 28, 28, 28, 6, 10, 10, 12, 13, 6, 8, 11, 10, 10, 8, 11, 8, 6, 6, 6,
		5, 5, 5, 6, 6, 6, 6, 6, 6, 6, 7, 8, 15, 6, 12, 10, 13, 6, 7, 7, 7, 7, 7, 7,
		7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 8, 7, 8, 13, 19, 13, 14, 6,
		15, 5, 6, 5, 6, 5, 6, 6, 6, 5, 7, 7, 6, 6, 6, 5, 6, 7, 6, 5, 5, 6, 7, 7,
		7, 7, 7, 15, 11, 14, 13, 28, 20, 22, 20, 20, 22, 22, 22, 23, 22, 23, 23, 23, 23, 23, 24, 23,
		24, 24, 22, 23, 24, 23, 23, 23, 23, 21, 22, 23, 22, 23, 23, 24, 22, 21, 20, 22, 22, 23, 23, 21,
		23, 22, 22, 24, 21, 22, 23, 23, 21, 21, 22, 21, 23, 22, 23, 23, 20, 22, 22, 22, 23, 22, 22, 23,
		26, 26, 20, 19, 22, 23, 22, 25, 26, 26, 26, 27, 27, 26, 24, 25, 19, 21, 26, 27, 27, 26, 27, 24,
		21, 21, 26, 26, 28, 27, 27, 27, 20, 24, 20, 21, 22, 21, 21, 23, 22, 22, 25, 25, 24, 24, 26, 23,
		26, 27, 26, 26, 27, 27, 27, 27, 27, 28, 27, 27, 27, 27, 27, 26, 30,
	};

	/**
	 * The code as a binary tree. Node n's children are at {@code tree[2n]} and {@code tree[2n + 1]}: a positive entry is
	 * another node, a negative one is the symbol {@code -entry - 1}.
	 */
	private static final int[] HUFFMAN_TREE = buildTree();

	private static int[] buildTree () {
		int[] tree = new int[2 * 512];
		int nodes = 1;
		for (int symbol = 0; symbol < HUFFMAN_CODES.length; symbol++) {
			int node = 0;
			for (int bit = HUFFMAN_LENGTHS[symbol] - 1; bit >= 0; bit--) {
				int slot = 2 * node + ((HUFFMAN_CODES[symbol] >>> bit) & 1);
				if (bit == 0) {
					tree[slot] = -symbol - 1;
				} else {
					if (tree[slot] == 0) tree[slot] = nodes++;
					node = tree[slot];
				}
			}
		}
		return tree;
	}

	// --- Encoding ---

	/** Encodes a header block. Names must be lower case. */
	static byte[] encode (String... namesAndValues) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		// Required Insert Count and Base, both zero: nothing here refers to the dynamic table.
		out.write(0);
		out.write(0);
		for (int i = 0; i < namesAndValues.length; i += 2) {
			String name = namesAndValues[i], value = namesAndValues[i + 1];
			int nameIndex = -1, exactIndex = -1;
			for (int j = 0; j < STATIC.length && exactIndex < 0; j++) {
				if (!STATIC[j][0].equals(name)) continue;
				if (nameIndex < 0) nameIndex = j;
				if (STATIC[j][1].equals(value)) exactIndex = j;
			}
			if (exactIndex >= 0) {
				writeInt(out, 0xC0, 6, exactIndex);
				continue;
			}
			if (nameIndex >= 0) {
				writeInt(out, 0x50, 4, nameIndex);
			} else {
				writeString(out, 0x20, 3, name);
			}
			writeString(out, 0, 7, value);
		}
		return out.toByteArray();
	}

	private static void writeInt (ByteArrayOutputStream out, int flags, int prefixBits, int value) {
		int max = (1 << prefixBits) - 1;
		if (value < max) {
			out.write(flags | value);
			return;
		}
		out.write(flags | max);
		value -= max;
		while (value >= 128) {
			out.write((value & 0x7F) | 0x80);
			value >>>= 7;
		}
		out.write(value);
	}

	private static void writeString (ByteArrayOutputStream out, int flags, int prefixBits, String text) {
		byte[] bytes = text.getBytes(StandardCharsets.ISO_8859_1);
		writeInt(out, flags, prefixBits, bytes.length);
		out.write(bytes, 0, bytes.length);
	}

	// --- Decoding ---

	/**
	 * Decodes a header block.
	 *
	 * @return each header's name followed by its value
	 * @throws Http3Error if the block is malformed or refers to the dynamic table
	 */
	static List<String> decode (byte[] block) {
		return new Decoder(block).run();
	}

	private static final class Decoder {
		private final byte[] in;
		private int position;

		Decoder (byte[] in) {
			this.in = in;
		}

		List<String> run () {
			if (readInt(8) != 0) throw failure("it refers to the dynamic table");
			readInt(7);
			List<String> headers = new ArrayList<>();
			while (position < in.length) {
				int first = in[position] & 0xFF;
				if ((first & 0x80) != 0) {
					// Indexed field line.
					if ((first & 0x40) == 0) throw failure("it refers to the dynamic table");
					String[] entry = staticEntry(readInt(6));
					headers.add(entry[0]);
					headers.add(entry[1]);
				} else if ((first & 0x40) != 0) {
					// Literal field line with a name reference.
					if ((first & 0x10) == 0) throw failure("it refers to the dynamic table");
					headers.add(staticEntry(readInt(4))[0]);
					headers.add(readString(7));
				} else if ((first & 0x20) != 0) {
					// Literal field line with a literal name.
					headers.add(readString(3));
					headers.add(readString(7));
				} else {
					throw failure("it refers to the dynamic table");
				}
			}
			return headers;
		}

		private String[] staticEntry (int index) {
			if (index >= STATIC.length) throw failure("it refers to static table entry " + index);
			return STATIC[index];
		}

		/** Reads an integer whose first byte has {@code prefixBits} low bits of value. */
		private int readInt (int prefixBits) {
			if (position >= in.length) throw failure("it is cut short");
			int max = (1 << prefixBits) - 1;
			int value = in[position++] & max;
			if (value < max) return value;
			for (int shift = 0; shift <= 21; shift += 7) {
				if (position >= in.length) throw failure("it is cut short");
				int next = in[position++] & 0xFF;
				value += (next & 0x7F) << shift;
				if ((next & 0x80) == 0) return value;
			}
			throw failure("it has an integer that is too large");
		}

		/** Reads a string whose length has {@code prefixBits} bits in its first byte, preceded by the Huffman flag. */
		private String readString (int prefixBits) {
			if (position >= in.length) throw failure("it is cut short");
			boolean huffman = (in[position] & (1 << prefixBits)) != 0;
			int length = readInt(prefixBits);
			if (length > in.length - position) throw failure("it is cut short");
			String text = huffman ? decodeHuffman(position, length)
				: new String(in, position, length, StandardCharsets.ISO_8859_1);
			position += length;
			return text;
		}

		private String decodeHuffman (int offset, int length) {
			StringBuilder text = new StringBuilder(length * 2);
			int node = 0, pendingBits = 0;
			boolean pendingAllOnes = true;
			for (int i = offset; i < offset + length; i++) {
				for (int bit = 7; bit >= 0; bit--) {
					int value = (in[i] >> bit) & 1;
					int next = HUFFMAN_TREE[2 * node + value];
					if (next == 0) throw failure("it has an invalid Huffman code");
					if (next < 0) {
						int symbol = -next - 1;
						if (symbol == 256) throw failure("it has an invalid Huffman code");
						text.append((char)symbol);
						node = 0;
						pendingBits = 0;
						pendingAllOnes = true;
					} else {
						node = next;
						pendingBits++;
						pendingAllOnes &= value == 1;
					}
				}
			}
			// What is left over must be padding: fewer than eight bits, all ones.
			if (pendingBits > 7 || !pendingAllOnes) throw failure("it has invalid Huffman padding");
			return text.toString();
		}

		private static Http3Error failure (String what) {
			return new Http3Error(Http3Error.QPACK_DECOMPRESSION_FAILED, "A header block could not be read: " + what);
		}
	}
}

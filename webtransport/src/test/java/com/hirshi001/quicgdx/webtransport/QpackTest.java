package com.hirshi001.quicgdx.webtransport;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

class QpackTest {
	private static byte[] bytes (int... values) {
		byte[] result = new byte[values.length];
		for (int i = 0; i < values.length; i++)
			result[i] = (byte)values[i];
		return result;
	}

	@Test
	void whatIsEncodedDecodesToTheSame () {
		String[] headers = {":method", "CONNECT", ":protocol", "webtransport-h3", ":scheme", "https", ":authority",
			"game.example:7777", ":path", "/play?room=4", "origin", "https://game.example", "x-frame-options", "sameorigin",
			"x-custom-header-with-a-long-name", ""};
		assertEquals(Arrays.asList(headers), Qpack.decode(Qpack.encode(headers)));
	}

	@Test
	void usesTheStaticTableWhereItCan () {
		// Two zero bytes of prefix, then entry 25 of the static table.
		assertArrayEquals(bytes(0, 0, 0xC0 | 25), Qpack.encode(":status", "200"));
		// Entry 98 does not fit in the six bits of the first byte.
		assertArrayEquals(bytes(0, 0, 0xFF, 98 - 63), Qpack.encode("x-frame-options", "sameorigin"));
		assertEquals(Arrays.asList(":status", "404"), Qpack.decode(bytes(0, 0, 0xC0 | 27)));
	}

	@Test
	void decodesHuffmanCodedText () {
		// "www.example.com", as coded in RFC 7541, appendix C.4.1, as the value of :authority, static entry 0.
		byte[] block = bytes(0, 0, 0x50, 0x80 | 12, 0xf1, 0xe3, 0xc2, 0xe5, 0xf2, 0x3a, 0x6b, 0xa0, 0xab, 0x90, 0xf4, 0xff);
		assertEquals(Arrays.asList(":authority", "www.example.com"), Qpack.decode(block));

		// The same, with a Huffman coded literal name: "custom-key" and "custom-value" from appendix C.6.3 and C.4.3.
		byte[] literal = bytes(0, 0, 0x20 | 0x08 | 7, 8 - 7, 0x25, 0xa8, 0x49, 0xe9, 0x5b, 0xa9, 0x7d, 0x7f, 0x80 | 9, 0x25, 0xa8,
			0x49, 0xe9, 0x5b, 0xb8, 0xe8, 0xb4, 0xbf);
		assertEquals(Arrays.asList("custom-key", "custom-value"), Qpack.decode(literal));
	}

	@Test
	void refusesWhatItCannotRead () {
		List<byte[]> bad = Arrays.asList(
			// Says it needs entries from the dynamic table.
			bytes(1, 0, 0xC0),
			// An indexed line, a name reference and a post-base index, each into the dynamic table.
			bytes(0, 0, 0x80), bytes(0, 0, 0x40, 0), bytes(0, 0, 0x10),
			// Beyond the static table.
			bytes(0, 0, 0xFF, 99 - 63),
			// Cut short: no prefix, a value longer than what is left, an unfinished integer.
			bytes(0), bytes(0, 0, 0x50, 5, 'a'), bytes(0, 0, 0xFF),
			// Huffman: padding that is not all ones, and more than a byte of padding.
			bytes(0, 0, 0x50, 0x80 | 1, 0x00), bytes(0, 0, 0x50, 0x80 | 2, 0xFF, 0xFF));
		for (byte[] block : bad) {
			Http3Error error = assertThrows(Http3Error.class, () -> Qpack.decode(block), Arrays.toString(block));
			assertEquals(Http3Error.QPACK_DECOMPRESSION_FAILED, error.code);
		}
	}

	@Test
	void mapsErrorCodesIntoHttp3sAndBack () {
		assertEquals(0x52e4a40fa8dbL, WebTransportErrors.toHttp3(0));
		assertEquals(0x52e5ac983162L, WebTransportErrors.toHttp3(0xFFFFFFFFL));
		for (long code : new long[] {0, 1, 0x1d, 0x1e, 0x1f, 0x3b, 0x3c, 1000, 123456789, 0xFFFFFFFEL, 0xFFFFFFFFL}) {
			long http3 = WebTransportErrors.toHttp3(code);
			// HTTP/3 keeps every value of this form for itself.
			assertEquals(false, (http3 - 0x21) % 0x1f == 0, "code " + code);
			assertEquals(code, WebTransportErrors.fromHttp3(http3));
		}
		// Codes that carry no application code.
		assertEquals(0, WebTransportErrors.fromHttp3(0x10c));
		assertEquals(0, WebTransportErrors.fromHttp3(WebTransportErrors.SESSION_GONE));
		assertEquals(0, WebTransportErrors.fromHttp3(0x52e5ac983163L));
	}
}

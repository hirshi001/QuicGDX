/**
 * What the browser clients share. In a browser, QUIC is the browser's business: a page gets a WebTransport object and
 * nothing lower. {@link com.hirshi001.quicgdx.web.WebQuicClient} implements the game-facing API on that object, by way of a
 * small piece of JavaScript, {@link com.hirshi001.quicgdx.web.WebTransportScript}. Each way of running Java in a browser
 * supplies only the calls into that JavaScript, as a {@link com.hirshi001.quicgdx.web.WebTransportBridge}.
 */
package com.hirshi001.quicgdx.web;

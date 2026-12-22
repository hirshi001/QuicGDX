/**
 * A chat room: one server, and clients for the desktop and for browsers that differ only in how they read what is typed and
 * show what is said.
 * <ul>
 * <li>{@link com.hirshi001.quicgdx.examples.chat.ChatServer} accepts both kinds of client and passes what each says on to
 * all.</li>
 * <li>{@link com.hirshi001.quicgdx.examples.chat.ChatSession} is the client's side of the conversation, written once
 * against the API every platform shares.</li>
 * <li>{@link com.hirshi001.quicgdx.examples.chat.DesktopChat} and
 * {@link com.hirshi001.quicgdx.examples.chat.BrowserChat} put a console and a web page around it.</li>
 * <li>{@link com.hirshi001.quicgdx.examples.chat.Messages} turns a stream, which is a flow of bytes, into separate
 * messages.</li>
 * </ul>
 * Each client opens one two-way stream. The first message on it is the client's name, and each one after is something it
 * said; the server sends back on the same stream every line the room should see. Datagrams are used for {@code /ping}.
 */
package com.hirshi001.quicgdx.examples.chat;

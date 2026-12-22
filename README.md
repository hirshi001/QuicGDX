# QuicGdx

Cross-platform networking for [libGDX](https://libgdx.com). One server accepts
both raw **QUIC** connections (desktop, Android) and **WebTransport**
connections (browsers), and clients share a single API.

## Modules

| Module   | Artifact         | Java | Purpose                                                    |
|----------|------------------|------|------------------------------------------------------------|
| `core`   | `quicgdx-core`   | 8    | The API games use. GWT/TeaVM compatible.                   |
| `ngtcp2` | `quicgdx-ngtcp2` | 8    | JNI bindings to ngtcp2 and OpenSSL (native code).          |
| `transport` | `quicgdx-transport` | 8 | Datagram transports. Knows nothing about QUIC.        |
| `quicengine` | `quicgdx-quicengine` | 8 | QUIC engine. Depends on `transport`, not on `core`.  |
| `webtransport` | `quicgdx-webtransport` | 8 | WebTransport sessions on the engine's connections.   |
| `client` | `quicgdx-client` | 8    | `NativeQuicClient`: raw QUIC client for desktop and Android. |
| `server` | `quicgdx-server` | 17   | `NativeQuicServer`: accepts QUIC and WebTransport clients. |
| `web`    | `quicgdx-web`    | 8    | What the two browser clients share.                        |
| `gwt`    | `quicgdx-gwt`    | 8    | `GwtQuicClient`: browser client for the libGDX GWT backend. |
| `teavm`  | `quicgdx-teavm`  | 11   | `TeaVmQuicClient`: browser client for the TeaVM backend.   |
| `netty`  | `quicgdx-netty`  | 17   | Servers and clients on Netty event loops. Optional.        |
| `examples` | not published | 17   | A chat room showing the library in use.                    |

The `core`, `web` and `gwt` jars include their Java sources, as the GWT compiler
requires. GWT projects inherit `com.hirshi001.quicgdx.gwt.QuicGdxGwt`.

## Using it

A server, which serves desktop, Android and browser clients alike:

```java
SelfSignedCertificate certificate = SelfSignedCertificate.generate("localhost", 14);
QuicServer server = NativeQuicServer.create(new QuicServerConfig(7777, certificate.certificatePem, certificate.privateKeyPem));
server.setAcceptor(connection -> new ConnectionListener() {
    public StreamListener onStreamOpened (QuicConnection c, QuicStream stream) { ... }
    public void onDatagram (QuicConnection c, byte[] data, int offset, int length) { ... }
});
server.start();
// every tick:
server.update();
```

A client. Only the first line differs by platform: `NativeQuicClient` on
desktop and Android, `GwtQuicClient` or `TeaVmQuicClient` in a browser.

```java
QuicClient client = new NativeQuicClient();
ConnectOptions options = new ConnectOptions("localhost", 7777);
options.serverCertificateHashes = new byte[][] {certificate.sha256()};   // for a self-signed certificate
QuicConnection connection = client.connect(options, myListener);
// every frame:
client.update();
```

Everything happens inside `update()`, including every call to a listener, and
no threads are used.

## Choosing what is sent first

When a connection has more to send than the network will take at once, it
sends datagrams first and then gives each stream a turn. A `SendScheduler`
replaces that with any rule you like. It is asked before each packet which of
the streams with data waiting should go first:

```java
connection.setSendScheduler((c, ready, datagramWaiting, budget) -> {
    if (datagramWaiting) return null;          // null: the usual order, datagrams first
    QuicStream best = null;                    // ready is empty when only a datagram is waiting
    for (QuicStream stream : ready)
        if (best == null || priorityOf(stream) > priorityOf(best)) best = stream;
    return best;
});
```

The scheduler is asked again for the same packet until it returns null or
the packet is full, so one packet can carry something of several streams.
`budget.limit(n)` caps how many bytes the stream it returns gets, and
`budget.remaining()` says roughly how much room is left:

```java
connection.setSendScheduler((c, ready, datagramWaiting, budget) -> {
    if (!ready.contains(voice)) return null;   // had its share of this packet; the rest in turn
    budget.limit(400);                          // voice gets some of every packet, never all of one
    return voice;
});
```

The scheduler is asked whenever anything of yours could be sent, even one
stream on its own, because it may also decide to send nothing yet.
`budget.hold()` keeps everything else out of the packet, and with no stream
named, sends nothing of yours at all. What is held stays queued, and the
scheduler is asked again at the next `update()`:

```java
connection.setSendScheduler((c, ready, datagramWaiting, budget) -> {
    if (paused) budget.hold();
    return null;
});
```

It works for raw QUIC connections on both sides and for the server's side of
WebTransport connections. Browsers order their own sending, so there it does
nothing. It is only asked while there is a choice to make, and it is called
per packet, so it should be quick.

## Using several processors

Everything above runs on the one thread that calls `update()`. A server that
needs more than one processor for its networking can use `ShardedQuicServer`
instead, which runs several servers ("shards") behind one port, each on a
thread of its own:

```java
ShardedQuicServer server = ShardedQuicServer.create(config, 4);   // 4 threads
server.setAcceptor(connection -> myConnectionListener);
server.start();                                                   // no update() to call
```

Each connection belongs to one shard for life, and its callbacks always come
on that shard's thread. The rules that follow from that:

- The acceptor, and anything listeners share, must be thread-safe.
- Use a connection only on its own thread: inside its callbacks, or through
  `server.execute(connection, task)`, which runs the task there. That is how
  to send to one connection from another's callback or from a game thread.

The number of shards can be changed while the server runs, with
`server.setShardCount(n)`. Nobody is disconnected: added shards take a share
of new connections, and removed ones keep the connections they have and stop
once those have ended.

It works by having each shard issue connection IDs that name it, so the
socket's thread can tell from a packet alone which shard it is for. How an ID
names its shard is decided by a `ConnectionIdHandler`, which can be replaced
by passing one to `ShardedQuicServer.create`.

## On Netty

The optional `netty` module runs a server or client on a Netty event loop,
with a Netty datagram channel as its socket. Nothing needs updating: packets
are handled as they arrive and timers are scheduled on the loop.

```java
EventLoopGroup group = new NioEventLoopGroup(1);
NettyQuicServer server = NettyQuicServer.create(config, group, NioDatagramChannel.class);
server.setAcceptor(connection -> myConnectionListener);
server.start();

NettyQuicClient client = NettyQuicClient.create(group, NioDatagramChannel.class);
client.connect(options, myConnectionListener);
```

Listeners are called on the channel's event loop, and connections may be
used only there; from other threads go through
`server.eventLoop().execute(...)`. Any Netty transport works (NIO, epoll,
kqueue), and a `Bootstrap` can be passed instead to set channel options.

## Examples

The `examples` module has a chat room: one server, a desktop client and a
browser client, the two clients sharing all their code but the line that
makes the `QuicClient`.

```
./gradlew :examples:chatServer -q --console=plain
```

The server prints the command that starts a desktop client and the address
of the page for a browser. Type to talk; `/ping` measures the round trip with
a datagram, and `/quit` leaves. The sources are in
`examples/src/main/java/com/hirshi001/quicgdx/examples/chat`, and
`package-info.java` there says what each class is for.

## Layers

The library is built in four layers, lowest first. Each depends only on the
ones below it, and the lower three can be used without the easy API.

1. **Transport** (`com.hirshi001.quicgdx.transport`, in `transport`): moves
   datagrams and knows nothing about QUIC. `DatagramTransport` is a
   non-blocking socket-like interface: `send` a packet, `receive` a packet,
   singly or in batches (`DatagramBatch`). `UdpTransport` implements it on a
   plain Java UDP socket, and receives in one of three ways chosen when it is
   created: single polls, batched polls, or a `DatagramListener` callback.
2. **Engine** (`com.hirshi001.quicgdx.engine`, in `quicengine`): QUIC with no I/O.
   `QuicEngine` is given received datagrams and the time, and sends its own
   through a `DatagramTransport`. It opens no sockets and starts no threads,
   so it can sit on UDP, Netty, or a direct link between two engines.
   `NativeQuicEngine` implements it on ngtcp2 and OpenSSL.
3. **WebTransport** (`com.hirshi001.quicgdx.webtransport`, in
   `webtransport`): what browsers speak. `WebTransportHandler` takes the
   engine's connections that negotiated `h3` and turns each into a
   `WebTransportSession`, with streams and datagrams like a QUIC connection's.
   Server side only. To try a browser against it, run
   `./gradlew :webtransport:browserTestServer` and open the page it prints.
4. **Easy API** (`com.hirshi001.quicgdx`, in `core`): `QuicClient`,
   `QuicConnection`, `QuicStream` and their listeners, and `QuicServer` in
   `server`. `NativeQuicClient` and `NativeQuicServer` implement it by wrapping
   the layers below, whose own types know nothing of this one.

Browsers implement QUIC themselves, so the web clients implement the easy API
directly on the browser's WebTransport and do not use the engine.

### Using the engine directly

```java
// Server: a certificate is what lets an engine accept connections.
SelfSignedCertificate certificate = SelfSignedCertificate.generate("localhost", 14);
QuicEngineConfig config = new QuicEngineConfig();
config.certificateChainPem = certificate.certificatePem;
config.privateKeyPem = certificate.privateKeyPem;
QuicEngine server = new NativeQuicEngine(config);
server.setAcceptor(connection -> myConnectionListener);
server.start();
UdpTransport transport = new UdpTransport(new InetSocketAddress(7777), ReceiveMode.SINGLE);

// Client: told to recognise that certificate by its hash.
QuicEngine client = new NativeQuicEngine(new QuicEngineConfig());
EngineConnectOptions options = new EngineConnectOptions("localhost");
options.serverCertificateHashes = new byte[][] {certificate.sha256()};
EngineConnection connection = client.connect(serverAddress, options, myListener, System.nanoTime());

// Either side, every tick:
SocketAddress from;
while ((from = transport.receive(buffer.clear())) != null) {
    engine.receive(from, buffer.flip(), System.nanoTime());
}
long wakeAt = engine.advance(System.nanoTime(), transport);
```

Not handled by the engine yet: a peer whose address changes
mid-connection, resuming earlier sessions, and protection against floods of
connection attempts.

## Testing in a browser

The browser clients cannot be unit tested, so each is compiled into a page
that runs a fixed scenario against a real server and reports each step:

```
./gradlew :teavm:browserTestCompile     # or :gwt:browserTestCompile
./gradlew :server:browserClientTestServer --args="$PWD/teavm/build/browser-test"
```

Then open `http://localhost:8080/`. Results appear on the page and in the
server's output. Both pass in Chrome; other browsers have not been tried.

## Native code

QUIC itself comes from [ngtcp2](https://github.com/ngtcp2/ngtcp2) (MIT), a C
library, and the TLS 1.3 it requires from [OpenSSL](https://www.openssl.org)
3.5 (Apache 2.0). The `ngtcp2` module downloads pinned releases of both,
checks their SHA-256, builds OpenSSL as static libraries, and compiles ngtcp2
and the JNI glue with [gdx-jnigen](https://github.com/libgdx/gdx-jnigen) into
one shared library, packaged as `quicgdx-ngtcp2-platform` natives jars.

The JNI glue is written inline in the Java sources of the `ngtcp2` module, in
the comment that follows each `native` method. The larger part of the native
code, which runs a connection, is plain C++ in `ngtcp2/src/main/native`.

```sh
./gradlew :ngtcp2:jnigenBuildHost          # compile for this machine
./gradlew :ngtcp2:jnigenPackageAllDesktop  # bundle built libraries into the natives jar
./gradlew :ngtcp2:test                     # both of the above, then run the tests
```

Building needs a C/C++ compiler (`clang` on macOS, `gcc` on Linux), `perl` and
`make`. The first build compiles OpenSSL, which takes under a minute; after
that it is restored from Gradle's build cache, even after `clean`. Other
desktop targets are built with the matching `jnigenBuild...` task on a machine
or CI runner that has the toolchain for them.

## Building

```sh
./gradlew build                 # compile and test everything
./gradlew publishToMavenLocal   # install com.hirshi001:quicgdx-* locally
```

Dependency versions live in `gradle/libs.versions.toml`.

## Licence

QuicGDX is licensed under the [Apache License, Version 2.0](LICENSE). The
native libraries it builds include ngtcp2 (MIT) and OpenSSL (Apache 2.0); see
[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).

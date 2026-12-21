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

The `core`, `web` and `gwt` jars include their Java sources, as the GWT compiler
requires. GWT projects inherit `com.hirshi001.quicgdx.gwt.QuicGdxGwt`.

## Using it

A server, which serves desktop, Android and browser clients alike:

```java
SelfSignedCertificate certificate = SelfSignedCertificate.generate("localhost", 14);
QuicServer server = new NativeQuicServer(new QuicServerConfig(7777, certificate.certificatePem, certificate.privateKeyPem));
server.setAcceptor(connection -> new ConnectionListener() {
    public StreamListener onStreamOpened (QuicConnection c, QuicStream stream) { ... }
    public void onDatagram (QuicConnection c, byte[] data, int offset, int length) { ... }
});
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

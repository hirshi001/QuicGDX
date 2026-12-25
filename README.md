# QuicGDX

QUIC networking for [libGDX](https://libgdx.com) games. One server accepts
desktop clients (**QUIC**) and browser clients (**WebTransport**) on the same
port, and every client uses the same API.

- Reliable streams and unreliable datagrams on one encrypted connection
- No threads: everything runs inside `update()`
- Optional multi-threaded server and Netty support

## Status

Not released yet (`0.1.0-SNAPSHOT`).

| Platform | State |
|---|---|
| Desktop | Works. Built and tested on macOS arm64 only. |
| Browsers | Works with GWT and TeaVM. Tested in Chrome only. |
| Android | Native libraries for Android 5.0 and later. Tried on emulators only: see [Android](#android). |
| iOS | Natives build for devices and simulators. Not yet run on either. |

## Modules

| Module | Java | Purpose |
|---|---|---|
| `core` | 8 | The API games use |
| `client` | 8 | Desktop client |
| `server` | 17 | Server for desktop and browser clients |
| `gwt` | 8 | Browser client for the GWT backend |
| `teavm` | 11 | Browser client for the TeaVM backend |
| `web` | 8 | Shared by `gwt` and `teavm` |
| `netty` | 17 | Run on Netty (optional) |
| `webtransport` | 8 | WebTransport, server side |
| `quicengine` | 8 | The QUIC engine |
| `transport` | 8 | UDP sockets |
| `ngtcp2` | 8 | Native code |
| `smoke` | 8 | Tries the client on a platform that cannot run the tests |
| `examples` | 17 | A chat room |

- Artifacts are `com.hirshi001:quicgdx-<module>`
- Shared game code needs `core`. Desktop and Android add `client`, browsers
  add `gwt` or `teavm`, the server adds `server`
- GWT projects inherit `com.hirshi001.quicgdx.gwt.QuicGdxGwt`

- All callbacks run inside `update()`. No threads are used.
- A self-signed certificate is trusted by its hash. Browsers only allow this
  for certificates valid for 14 days or less.
- A certificate from a certificate authority needs no hash.

### Streams and datagrams

```java
QuicStream stream = connection.openStream(true, new StreamListener() { // 1
    public void onData (QuicStream s, byte[] data, int offset, int length) { ... } // 2
    public void onFinished (QuicStream s) { ... } // 3
});
stream.write(bytes, 0, bytes.length);
stream.finish();                            

connection.sendDatagram(bytes, 0, bytes.length);
```
1. True for bidirectional streams, false for unidirectional streams
2. Callback for received data
3. Callback for stream close

### Without a loop of your own

```java
EventLoopQuicServer server = EventLoopQuicServer.create(config); // 1
server.setAcceptor(connection -> myConnectionListener);
server.start(); // 2
server.execute(() -> connection.sendDatagram(bytes, 0, bytes.length)); // 3
```

1. Instead of `NativeQuicServer`
2. Runs on its own thread, which sleeps until a packet arrives or a timer is due. No `update()` to call
3. Callbacks run on that thread. From other threads, use connections through `execute`

## Scheduling streams

By default datagrams are sent first, then streams take turns. A
`SendScheduler` lets you choose.

```java
connection.setSendScheduler((c, ready, datagramWaiting, remaining) -> { // 1
    if (paused) return SendBudget.hold(); // 2
    if (datagramWaiting) return SendBudget.usual(); // 3
    return SendBudget.of(400, ready.get(0)); // 4
});
```

1. Called before each packet. `ready` is the streams with data to send. It is empty when only a datagram is waiting
2. Send nothing for now. Asked again on the next `update()`
3. Keep the default order
4. Send at most 400 bytes from this stream. `SendBudget.of(stream)` sends as much as fits. Called again for the same packet until it is full, so streams can share a packet

- Called for every packet, so keep it fast
- Does nothing in browser clients

## Multiple threads

```java
ShardedQuicServer server = ShardedQuicServer.create(config, 4); // 1
server.setAcceptor(connection -> myConnectionListener); // 2
server.start(); // 3

server.execute(connection, () -> connection.close(0, "bye")); // 4
server.setShardCount(8); // 5
```

1. One port, 4 threads ("shards")
2. Called on the shard threads, so it must be thread-safe
3. No `update()` to call
4. A connection stays on one thread. Use it only in its callbacks or through `execute`
5. Change the number of threads while running. Nobody is disconnected

## Netty

```java
EventLoopGroup group = new NioEventLoopGroup(1);
NettyQuicServer server = NettyQuicServer.create(config, group, NioDatagramChannel.class); // 1
server.setAcceptor(connection -> myConnectionListener);
server.start(); // 2

NettyQuicClient client = NettyQuicClient.create(group, NioDatagramChannel.class);
client.connect(options, myConnectionListener);
```

1. Any Netty datagram channel works (NIO, epoll, kqueue)
2. No `update()` to call. Callbacks run on the event loop

From other threads, use `server.eventLoop().execute(...)`.

## Example

A chat room with a desktop client and a browser client:

```sh
./gradlew :examples:chatServer -q --console=plain
```

The server prints how to start each client. `/ping` and `/quit` are commands.
Source: `examples/src/main/java/com/hirshi001/quicgdx/examples/chat`

## Layers

| Layer | Module | What it does |
|---|---|---|
| Easy API | `core`, `client`, `server` | `QuicClient`, `QuicServer`, connections and streams |
| WebTransport | `webtransport` | Browser sessions on the engine (server side) |
| Engine | `quicengine` | QUIC with no sockets and no threads |
| Transport | `transport` | Sends and receives datagrams |

Each layer only uses the ones below it. Browser clients use the browser's own
WebTransport and skip the engine.

### Using the engine directly

```java
QuicEngineConfig config = new QuicEngineConfig(); // 1
config.certificateChainPem = certificate.certificatePem;
config.privateKeyPem = certificate.privateKeyPem;
QuicEngine engine = new NativeQuicEngine(config);
engine.setAcceptor(connection -> myConnectionListener); // 2
UdpTransport transport = new UdpTransport(new InetSocketAddress(7777)); // 3

while (true) {
    SocketAddress from;
    while ((from = transport.receive(buffer.clear())) != null) {
        engine.receive(from, buffer.flip(), System.nanoTime()); // 4
    }
    long wakeAt = engine.advance(System.nanoTime(), transport); // 5
}
```

1. Timeouts and limits are set here. A peer can open 100 streams at once by default
2. Server only. A client calls `engine.connect(...)` instead
3. Any `DatagramTransport` works
4. Give the engine each packet that arrives
5. Let the engine send. Returns when it next needs to run

To sleep instead of polling, put the socket on a selector of your own:

```java
Selector selector = Selector.open();
transport.register(selector); // 1
engine.setWakeListener(selector::wakeup); // 2

long millis = (wakeAt - System.nanoTime()) / 1_000_000;
if (millis > 0) selector.select(millis); // 3
selector.selectedKeys().clear();
```

1. The selector reports when a packet arrives
2. A write makes `wakeAt` out of date, so it ends the sleep
3. Returns on a packet, a wakeup, or when `wakeAt` is reached

Not supported yet:

- A peer changing address mid-connection
- Resuming earlier sessions
- Protection against connection floods

## Testing in a browser

```sh
./gradlew :teavm:browserTestCompile     # or :gwt:browserTestCompile
./gradlew :server:browserClientTestServer --args="$PWD/teavm/build/browser-test"
```

Then open `http://localhost:8080/`.

Or let headless Chrome do it, as CI does:

```sh
scripts/browser-test.sh teavm              # or gwt
```

## Android

Android uses the same `client` module as desktop, with its own native
libraries. In the Android project:

```kotlin
dependencies {
    implementation("com.hirshi001:quicgdx-client:$quicGdxVersion")
    // For each of arm64-v8a, armeabi-v7a and x86_64:
    natives("com.hirshi001:quicgdx-ngtcp2:$quicGdxVersion:natives-arm64-v8a")
    natives("com.hirshi001:quicgdx-transport:$quicGdxVersion:natives-arm64-v8a")
}
```

- `natives` is the configuration libGDX projects already copy `.so` files
  from. Nothing is published yet, so for now build the jars (below) and take
  them from `ngtcp2/build/jnigen/libs` and `transport/build/jnigen/libs`
- The manifest needs `<uses-permission android:name="android.permission.INTERNET"/>`
- Android 5.0 (API 21) and later. The libraries are aligned for 16 KB pages
- Rules for R8 are in the jars
- The 32-bit `x86` ABI is not built
- `quicgdx-transport` is optional: without it, datagrams are received through
  Java

Build the libraries with the Android NDK, on macOS or Linux:

```sh
export NDK_HOME=/path/to/android-ndk
./gradlew jnigenBuildAllAndroid jnigenPackageAllAndroid
scripts/check-android-natives.sh           # look the results over
```

What has been checked, and what has not:

- CI builds all three ABIs and checks each library's processor, alignment,
  dependencies and exported symbols
- CI runs `scripts/android-smoke.sh` on x86_64 emulators of Android 5.0 and
  15: a server and a client in one process connect, echo a stream and a
  datagram, and check certificates. It is started from the shell, not as an app
- Not tried: a real device, the ARM libraries running, an app built with the
  Android Gradle plugin and R8, or the unit tests on Android

## Native code

The `ngtcp2` module downloads [ngtcp2](https://github.com/ngtcp2/ngtcp2) and
[OpenSSL](https://www.openssl.org), checks their SHA-256, and builds them with
this project's C++ code (`ngtcp2/src/main/native`) into one library using
[gdx-jnigen](https://github.com/libgdx/gdx-jnigen).

```sh
./gradlew :ngtcp2:jnigenBuildHost          # build for this machine
./gradlew :ngtcp2:jnigenPackageAllDesktop  # package into the natives jar
./gradlew :transport:jnigenBuildHost :transport:jnigenPackageAllDesktop  # the transport's small socket library
```

Needs a C/C++ compiler, `perl` and `make`. For Android, see [Android](#android).

### iOS

```sh
./gradlew jnigenBuildAllIOS jnigenPackageAllIOS   # both native modules
scripts/check-ios-natives.sh                      # architectures, exports, jar contents
```

Needs a Mac with Xcode. Each module gets a `-natives-ios.jar` holding an
xcframework (arm64 devices, arm64 and x86_64 simulators, iOS 12.0 or later)
and the `robovm.xml` that makes RoboVM link it.

- Put `quicgdx-ngtcp2-natives-ios.jar` on the iOS project's classpath, as
  with libGDX's own natives. The transport's jar is optional: datagrams are
  received through Java on iOS.
- Connecting to a device on the local network makes iOS ask the user for
  permission. Set `NSLocalNetworkUsageDescription` in `Info.plist`.
- If the runtime's certificate authorities cannot be read, connect with
  `serverCertificateHashes`, or set `trustedCertificates`.
- Only the build is checked. Nothing has been run on a device or simulator.

## Building

```sh
./gradlew build                 # compile and test
./gradlew publishToMavenLocal   # install locally

./gradlew :quicengine:benchmark --args="4000"            # many connections
./gradlew :server:schedulerBenchmark --args="40 8 200"   # send scheduler
```

## Licence

[Apache License 2.0](LICENSE). The native library includes ngtcp2 (MIT) and
OpenSSL (Apache 2.0): see [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).

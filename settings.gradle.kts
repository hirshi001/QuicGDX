pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
    }
}

rootProject.name = "QuicGdx"

// Platform-agnostic API. Everything a game touches lives here.
include("core")
// Low-level JNI bindings to the ngtcp2 C library, built with gdx-jnigen.
include("ngtcp2")
include("transport")
include("quicengine")
include("webtransport")
include("client")
include("web")
// Server accepting both QUIC and WebTransport connections. JVM only.
include("server")
// WebTransport client for the libGDX GWT backend.
include("gwt")
// WebTransport client for the TeaVM backend (gdx-teavm).
include("teavm")
// Runs servers and clients on Netty event loops. Optional: nothing else depends on it.
include("netty")
// Tries the client stack on a platform that cannot run the unit tests. Not published.
include("smoke")
// Small programs showing the library in use. Not published.
include("examples")

dependencies {
    api(project(":server"))
    api(project(":client"))
    // Only what is common to Netty's transports is used, so any of them (NIO, epoll, kqueue) can be chosen by the caller.
    api(libs.netty.transport)

    // The natives the engine runs on, built for this machine by the ngtcp2 module.
    testRuntimeOnly(files("../ngtcp2/build/jnigen/libs/quicgdx-ngtcp2-natives-desktop.jar"))
    // The transport's own natives, for receiving datagrams in batches.
    testRuntimeOnly(files("../transport/build/jnigen/libs/quicgdx-transport-natives-desktop.jar"))
}

tasks.test {
    dependsOn(":ngtcp2:jnigenBuildHost", ":ngtcp2:jnigenPackageAllDesktop", ":transport:jnigenBuildHost", ":transport:jnigenPackageAllDesktop")
    jvmArgs("--enable-native-access=ALL-UNNAMED", "-Xcheck:jni")
}

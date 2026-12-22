dependencies {
    api(project(":quicengine"))

    // The natives the engine runs on, built for this machine by the ngtcp2 module.
    testRuntimeOnly(files("../ngtcp2/build/jnigen/libs/quicgdx-ngtcp2-natives-desktop.jar"))
    // The transport's own natives, for receiving datagrams in batches.
    testRuntimeOnly(files("../transport/build/jnigen/libs/quicgdx-transport-natives-desktop.jar"))
}

tasks.test {
    dependsOn(":ngtcp2:jnigenBuildHost", ":ngtcp2:jnigenPackageAllDesktop", ":transport:jnigenBuildHost", ":transport:jnigenPackageAllDesktop")
    jvmArgs("--enable-native-access=ALL-UNNAMED", "-Xcheck:jni")
}

// Runs a WebTransport server, and a web page that tests it, for trying real browsers against.
val testRuntime = the<SourceSetContainer>()["test"].runtimeClasspath
tasks.register<JavaExec>("browserTestServer") {
    group = "verification"
    description = "Runs a WebTransport server with a test page for browsers. Arguments: [quicPort] [httpPort]."
    dependsOn(":ngtcp2:jnigenBuildHost", ":ngtcp2:jnigenPackageAllDesktop", ":transport:jnigenBuildHost", ":transport:jnigenPackageAllDesktop")
    classpath = testRuntime
    mainClass.set("com.hirshi001.quicgdx.webtransport.BrowserTestServer")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

dependencies {
    api(project(":core"))
    api(project(":quicengine"))
    api(project(":webtransport"))
    // For the adapters that present the engine's connections through the core API, which the client uses too.
    implementation(project(":client"))

    testImplementation(libs.gdx.backend.headless)
    // The natives the engine runs on, built for this machine by the ngtcp2 module.
    testRuntimeOnly(files("../ngtcp2/build/jnigen/libs/quicgdx-ngtcp2-natives-desktop.jar"))
    // The transport's own natives, for receiving datagrams in batches.
    testRuntimeOnly(files("../transport/build/jnigen/libs/quicgdx-transport-natives-desktop.jar"))
}

tasks.test {
    dependsOn(":ngtcp2:jnigenBuildHost", ":ngtcp2:jnigenPackageAllDesktop", ":transport:jnigenBuildHost", ":transport:jnigenPackageAllDesktop")
    jvmArgs("--enable-native-access=ALL-UNNAMED", "-Xcheck:jni")
}

// Serves a compiled browser test page (see the teavm and gwt modules) and the server it talks to.
val testRuntime = the<SourceSetContainer>()["test"].runtimeClasspath
tasks.register<JavaExec>("browserClientTestServer") {
    group = "verification"
    description = "Runs the server the browser clients are tested against. Arguments: pageDir [quicPort] [httpPort] [secondsToFinish]."
    dependsOn(":ngtcp2:jnigenBuildHost", ":ngtcp2:jnigenPackageAllDesktop", ":transport:jnigenBuildHost", ":transport:jnigenPackageAllDesktop")
    classpath = testRuntime
    mainClass.set("com.hirshi001.quicgdx.server.BrowserClientTestServer")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

tasks.register<JavaExec>("schedulerBenchmark") {
    group = "verification"
    description = "Measures what a send scheduler costs per packet. Arguments: [megabytes] [busyStreams] [idleStreams]."
    dependsOn(":ngtcp2:jnigenBuildHost", ":ngtcp2:jnigenPackageAllDesktop", ":transport:jnigenBuildHost", ":transport:jnigenPackageAllDesktop")
    classpath = testRuntime
    mainClass.set("com.hirshi001.quicgdx.server.SchedulerBenchmark")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

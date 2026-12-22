dependencies {
    // This module knows nothing of the game-facing API in core.
    api(project(":transport"))
    implementation(project(":ngtcp2"))

    // The natives the engine runs on, built for this machine by the ngtcp2 module.
    testRuntimeOnly(files("../ngtcp2/build/jnigen/libs/quicgdx-ngtcp2-natives-desktop.jar"))
    // The transport's own natives, for receiving datagrams in batches.
    testRuntimeOnly(files("../transport/build/jnigen/libs/quicgdx-transport-natives-desktop.jar"))
}

tasks.test {
    dependsOn(":ngtcp2:jnigenBuildHost", ":ngtcp2:jnigenPackageAllDesktop", ":transport:jnigenBuildHost", ":transport:jnigenPackageAllDesktop")
    // Newer JDKs warn when a library is loaded without this. The JNI checker catches misuse of the native interface.
    jvmArgs("--enable-native-access=ALL-UNNAMED", "-Xcheck:jni")
}

val testRuntime = the<SourceSetContainer>()["test"].runtimeClasspath
tasks.register<JavaExec>("benchmark") {
    group = "verification"
    description = "Measures the engine's cost per tick with many connections. Arguments: [connections]."
    dependsOn(":ngtcp2:jnigenBuildHost", ":ngtcp2:jnigenPackageAllDesktop", ":transport:jnigenBuildHost", ":transport:jnigenPackageAllDesktop")
    classpath = testRuntime
    mainClass.set("com.hirshi001.quicgdx.engine.EngineBenchmark")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

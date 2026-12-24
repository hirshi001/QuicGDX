// One small program that puts the whole client stack to work on whatever it is run on: the native libraries, a
// handshake, streams, datagrams and certificate checking. It is how a platform that cannot run the unit tests, such as
// Android, is tried at all; see scripts/android-smoke.sh. Here on the desktop it also runs as a test.

dependencies {
    implementation(project(":client"))

    testRuntimeOnly(files("../ngtcp2/build/jnigen/libs/quicgdx-ngtcp2-natives-desktop.jar"))
    testRuntimeOnly(files("../transport/build/jnigen/libs/quicgdx-transport-natives-desktop.jar"))
}

// For running, not for depending on.
tasks.withType<AbstractPublishToMaven>().configureEach {
    enabled = false
}

tasks.test {
    dependsOn(":ngtcp2:jnigenBuildHost", ":ngtcp2:jnigenPackageAllDesktop", ":transport:jnigenBuildHost", ":transport:jnigenPackageAllDesktop")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

// Everything the program needs besides the native libraries, for scripts/android-smoke.sh to turn into Android's format.
tasks.register<Sync>("smokeClasspath") {
    description = "Collects the smoke program and the jars it runs with."
    from(tasks.named("jar"))
    from(configurations.named("runtimeClasspath"))
    into(layout.buildDirectory.dir("smoke-classpath"))
}

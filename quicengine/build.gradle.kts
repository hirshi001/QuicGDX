dependencies {
    // This module knows nothing of the game-facing API in core.
    api(project(":transport"))
    implementation(project(":ngtcp2"))

    // The natives the engine runs on, built for this machine by the ngtcp2 module.
    testRuntimeOnly(files("../ngtcp2/build/jnigen/libs/quicgdx-ngtcp2-natives-desktop.jar"))
}

tasks.test {
    dependsOn(":ngtcp2:jnigenBuildHost", ":ngtcp2:jnigenPackageAllDesktop")
    // Newer JDKs warn when a library is loaded without this. The JNI checker catches misuse of the native interface.
    jvmArgs("--enable-native-access=ALL-UNNAMED", "-Xcheck:jni")
}

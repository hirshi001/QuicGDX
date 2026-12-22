dependencies {
    // Only for small utilities such as Disposable.
    api(libs.gdx)
    // For receiving several datagrams with one system call, where the native library offers it. Without the library,
    // as on a platform it is not built for, the transport receives through Java alone.
    implementation(project(":ngtcp2"))

    testRuntimeOnly(files("../ngtcp2/build/jnigen/libs/quicgdx-ngtcp2-natives-desktop.jar"))
}

tasks.test {
    dependsOn(":ngtcp2:jnigenBuildHost", ":ngtcp2:jnigenPackageAllDesktop")
    // Newer JDKs warn when a library is loaded without this. The JNI checker catches misuse of the native interface.
    jvmArgs("--enable-native-access=ALL-UNNAMED", "-Xcheck:jni")
}

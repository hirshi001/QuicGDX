import com.badlogic.gdx.jnigen.commons.AndroidABI
import com.badlogic.gdx.jnigen.commons.Architecture
import com.badlogic.gdx.jnigen.commons.Os
import com.badlogic.gdx.jnigen.gradle.JnigenExtension.ARM
import com.badlogic.gdx.jnigen.gradle.JnigenExtension.x64
import com.badlogic.gdx.jnigen.gradle.JnigenExtension.x86
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.StandardCopyOption

plugins {
    alias(libs.plugins.jnigen)
}

// A small native library of this module's own, for receiving several datagrams with one system call. It holds no
// third-party code. Without it, as on a platform it is not built for, the transport receives through Java alone.
val nativeLibName = "quicgdx-transport"

// The oldest macOS each architecture's library runs on, as for the ngtcp2 module's.
val macMinVersion = mapOf(Architecture.ARM to "11.0", Architecture.x86 to "10.13")

dependencies {
    // Only for small utilities such as Disposable.
    api(libs.gdx)
    // Finds the native library in its jar and loads it.
    implementation(libs.jnigen.loader)

    // The natives jar that jnigenPackageAllDesktop produces.
    testRuntimeOnly(files("build/jnigen/libs/$nativeLibName-natives-desktop.jar"))
}

jnigen {
    sharedLibName = nativeLibName

    all {
        headerDirs += arrayOf("src/main/native")
        cppFlags += arrayOf("-fvisibility=hidden", "-std=c++17")
        // The hand-written native code, next to what jnigen generates from the Java sources.
        cppIncludes = arrayOf("src/main/native/*.cpp")

        if (os == Os.MacOsX) {
            val minVersion = "-mmacosx-version-min=${macMinVersion.getValue(architecture)}"
            fun Array<String>.withMinVersion() =
                map { if (it.startsWith("-mmacosx-version-min=")) minVersion else it }.toTypedArray()
            cFlags = cFlags.withMinVersion()
            cppFlags = cppFlags.withMinVersion()
            linkerFlags = linkerFlags.withMinVersion()
        }
        if (os == Os.Android) {
            // As for the ngtcp2 module's library: Android 5.0 and later, with the C++ library inside and kept to itself,
            // and without debugging symbols.
            linkerFlags += "-Wl,--exclude-libs,ALL"
            androidApplicationMk += arrayOf(
                "APP_PLATFORM := android-21", "APP_STL := c++_static", "APP_STRIP_MODE := --strip-unneeded",
            )
        }
        // Only the JNI functions are exported from the framework.
        if (os == Os.IOS) linkerFlags += arrayOf("-Wl,-dead_strip", "-Wl,-exported_symbol,_Java_*")
    }

    addMac(x64, ARM)
    addMac(x64, x86)
    addLinux(x64, x86)
    addLinux(x64, ARM)
    addWindows(x64, x86)
    addAndroid(AndroidABI.ABI_ARM64_V8A)
    addAndroid(AndroidABI.ABI_ARMEABI_V7A)
    addAndroid(AndroidABI.ABI_x86_64)
    // iPhones and iPads, and the simulators of both kinds of Mac. Together they make one framework.
    addIOS()

    robovm {
        // As for the ngtcp2 module's library.
        minIOSVersion = "12.0"
        forceLinkClasses(arrayOf("com.hirshi001.quicgdx.transport.NativeUdp"))
    }
}

tasks.test {
    // Tests run against natives built for the machine running the build.
    dependsOn("jnigenBuildHost", "jnigenPackageAllDesktop")
    // Newer JDKs warn when a library is loaded without this. The JNI checker catches misuse of the native interface.
    jvmArgs("--enable-native-access=ALL-UNNAMED", "-Xcheck:jni")
}

// jnigen writes the natives jars itself, without a way to add files, so the licence is added once it has.
val noticeFiles = rootProject.files("LICENSE", "NOTICE")
val nativesJars = layout.buildDirectory.dir("jnigen/libs")
val noticesStaging = layout.buildDirectory.dir("jnigen/notices")
tasks.matching { it.name.startsWith("jnigenPackage") }.configureEach {
    inputs.files(noticeFiles)
    doLast {
        val staging = noticesStaging.get().asFile
        project.delete(staging)
        project.copy {
            from(noticeFiles)
            into(staging.resolve("META-INF"))
        }
        // Written into the jar in place. Ant's zip task cannot update the iOS jar, whose entries jnigen names oddly.
        nativesJars.get().asFile.listFiles { file -> file.name.endsWith(".jar") }?.forEach { jar ->
            FileSystems.newFileSystem(jar.toPath(), null as ClassLoader?).use { zip ->
                Files.createDirectories(zip.getPath("META-INF"))
                staging.resolve("META-INF").listFiles()?.forEach { notice ->
                    Files.copy(notice.toPath(), zip.getPath("META-INF", notice.name), StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
    }
}

import com.badlogic.gdx.jnigen.BuildTarget
import com.badlogic.gdx.jnigen.commons.AndroidABI
import com.badlogic.gdx.jnigen.commons.Architecture
import com.badlogic.gdx.jnigen.commons.Os
import com.badlogic.gdx.jnigen.commons.TargetType
import com.badlogic.gdx.jnigen.gradle.JnigenExtension.ARM
import com.badlogic.gdx.jnigen.gradle.JnigenExtension.x64
import com.badlogic.gdx.jnigen.gradle.JnigenExtension.x86
import java.io.FileOutputStream
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.inject.Inject

plugins {
    alias(libs.plugins.jnigen)
}

// The native library is built from two pinned source releases: ngtcp2 (QUIC)
// and OpenSSL (the TLS 1.3 handshake and packet encryption QUIC requires).
// Each tarball is downloaded and checked against its published SHA-256.
val ngtcp2Version = "1.27.0"
val ngtcp2Sha256 = "de9ca2a5b23715d465af6345272155a629fff0c4cd61e2cf4d60d1605dd22f77"
val ngtcp2Url = "https://github.com/ngtcp2/ngtcp2/releases/download/v$ngtcp2Version/ngtcp2-$ngtcp2Version.tar.gz"

// ngtcp2 needs the QUIC API that OpenSSL gained in 3.5, a long-term support release.
val opensslVersion = "3.5.10"
val opensslSha256 = "809c73022dfbda5dc7c6c6908cb838d59cbbace61c02f4e6b5cbf0b3c456ca03"
val opensslUrl = "https://github.com/openssl/openssl/releases/download/openssl-$opensslVersion/openssl-$opensslVersion.tar.gz"

// Paths are relative to this module, which is what jnigen resolves them against.
val ngtcp2SourceDir = "build/ngtcp2/ngtcp2-$ngtcp2Version"
val nativeLibName = "quicgdx-ngtcp2"

// The oldest macOS each architecture's library runs on. OpenSSL and the JNI
// library must agree, or the linker warns about mismatched objects.
val macMinVersion = mapOf(Architecture.ARM to "11.0", Architecture.x86 to "10.13")

// The oldest Android the libraries run on (5.0), which is also the oldest that libGDX and current NDKs support.
val androidMinApi = 21
// The oldest iOS the library runs on, for devices and simulators alike. OpenSSL and the JNI library must agree here too.
val iosMinVersion = "12.0"

dependencies {
    api(libs.jnigen.loader)

    // The natives jar that jnigenPackageAllDesktop produces.
    testRuntimeOnly(files("build/jnigen/libs/$nativeLibName-natives-desktop.jar"))
}

/** Downloads a file and fails unless it has the expected SHA-256. */
abstract class DownloadVerified : DefaultTask() {
    @get:Input
    abstract val url: Property<String>

    @get:Input
    abstract val sha256: Property<String>

    @get:OutputFile
    abstract val destination: RegularFileProperty

    @TaskAction
    fun download() {
        val file = destination.get().asFile
        file.parentFile.mkdirs()
        val connection = project.uri(url.get()).toURL().openConnection()
        connection.connectTimeout = 30_000
        connection.readTimeout = 30_000
        connection.getInputStream().use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != sha256.get()) {
            file.delete()
            throw GradleException("Checksum mismatch for ${url.get()}: expected ${sha256.get()} but got $actual")
        }
    }
}

/**
 * Builds OpenSSL's static libraries for one target and collects them, with
 * their headers, in [installDir]. Needs perl and make, so it runs on macOS
 * and Linux hosts only.
 */
@CacheableTask
abstract class BuildOpenSsl @Inject constructor(private val execOperations: ExecOperations) : DefaultTask() {
    /** The OpenSSL source release, as a .tar.gz with a single top-level directory. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val tarball: RegularFileProperty

    /** Arguments to OpenSSL's Configure script, starting with its name for the target. */
    @get:Input
    abstract val configureArgs: ListProperty<String>

    /** The Android NDK's directory, for an Android target. Its compilers do the building. */
    @get:Internal
    abstract val ndkDir: Property<String>

    /** Which NDK that is: another one's compilers build another library. */
    @get:Input
    @get:Optional
    val ndkRevision: Provider<String> = ndkDir.map { dir ->
        File(dir, "source.properties").takeIf { it.isFile }?.readLines()
            ?.firstOrNull { it.startsWith("Pkg.Revision") }?.substringAfter('=')?.trim() ?: "unknown"
    }

    // A build for the same target differs between hosts, which use different compilers.
    @get:Input
    val host: String = System.getProperty("os.name") + "/" + System.getProperty("os.arch")

    @get:OutputDirectory
    abstract val installDir: DirectoryProperty

    @TaskAction
    fun build() {
        val source = temporaryDir.resolve("source")
        val work = temporaryDir.resolve("build")
        for (dir in listOf(source, work)) {
            dir.deleteRecursively()
            dir.mkdirs()
        }
        val log = temporaryDir.resolve("build.log")
        log.delete()

        run(source, log, listOf("tar", "xzf", tarball.get().asFile.absolutePath, "--strip-components=1"))
        run(work, log, listOf("perl", source.resolve("Configure").absolutePath) + configureArgs.get())
        val jobs = Runtime.getRuntime().availableProcessors()
        run(work, log, listOf("make", "-j$jobs", "build_libs"))

        val install = installDir.get().asFile
        install.deleteRecursively()
        for (lib in listOf("libssl.a", "libcrypto.a")) {
            work.resolve(lib).copyTo(install.resolve("lib/$lib"))
        }
        // Most headers ship with the source; a few are generated by the build.
        for (includeRoot in listOf(source, work)) {
            includeRoot.resolve("include/openssl").listFiles { file -> file.extension == "h" }?.forEach {
                it.copyTo(install.resolve("include/openssl/${it.name}"), overwrite = true)
            }
        }
    }

    private fun run(workingDir: File, log: File, command: List<String>) {
        val result = FileOutputStream(log, true).use { output ->
            execOperations.exec {
                this.workingDir = workingDir
                commandLine(command)
                if (ndkDir.isPresent) {
                    // OpenSSL finds the NDK by this name, and its compilers on the path.
                    val ndk = File(ndkDir.get())
                    val toolchain = ndk.resolve("toolchains/llvm/prebuilt").listFiles { file -> file.isDirectory }?.firstOrNull()
                        ?: throw GradleException("No compilers in the Android NDK at $ndk")
                    environment("ANDROID_NDK_ROOT", ndk.absolutePath)
                    environment("PATH", toolchain.resolve("bin").absolutePath + File.pathSeparator + System.getenv("PATH"))
                }
                standardOutput = output
                errorOutput = output
                isIgnoreExitValue = true
            }
        }
        if (result.exitValue != 0) {
            throw GradleException("'${command.joinToString(" ")}' failed with exit code ${result.exitValue}. See $log")
        }
    }
}

fun registerDownload(name: String, version: String, url: String, sha256: String) =
    tasks.register<DownloadVerified>("download$name") {
        description = "Downloads the $name $version source tarball and verifies its checksum."
        this.url = url
        this.sha256 = sha256
        // Kept outside build/ so that `clean` does not force a new download.
        destination = rootProject.layout.projectDirectory.file(".gradle/downloads/${url.substringAfterLast('/')}")
    }

val downloadNgtcp2 = registerDownload("Ngtcp2", ngtcp2Version, ngtcp2Url, ngtcp2Sha256)
val downloadOpenssl = registerDownload("Openssl", opensslVersion, opensslUrl, opensslSha256)

val extractNgtcp2 by tasks.registering(Sync::class) {
    description = "Unpacks the ngtcp2 sources into the build directory."
    // The tarball's task is not found through resources.gzip, so on a fresh checkout nothing would fetch it.
    dependsOn(downloadNgtcp2)
    from(tarTree(resources.gzip(downloadNgtcp2.flatMap { it.destination })))
    into(layout.buildDirectory.dir("ngtcp2"))
    // Only the library and its OpenSSL glue are compiled: no examples or tests.
    include(listOf("lib/**", "crypto/shared.*", "crypto/ossl/**", "crypto/includes/**", "COPYING").map { "ngtcp2-$ngtcp2Version/$it" })
    includeEmptyDirs = false
}

/** Whether a jnigen target is the iOS simulator, which is built apart from iOS devices of the same architecture. */
fun isIosSimulator(target: BuildTarget) = target.os == Os.IOS && target.targetType == TargetType.SIMULATOR

/** Where [BuildOpenSsl] puts its output for a jnigen target, relative to this module. */
fun opensslInstallDir(target: BuildTarget) =
    // Every Android target has the same folder name in jnigen, whatever it is built for.
    if (target.os == Os.Android) "build/openssl-libs/android-${target.targetAndroidABI.abiString}"
    // jnigen gives an iOS device and the simulator of the same architecture one folder name.
    else "build/openssl-libs/${target.targetFolder}" + if (isIosSimulator(target)) "-simulator" else ""

/**
 * Where the Android NDK is, or null if the environment does not say. NDK_HOME is the name jnigen goes by; the others are
 * in common use.
 */
fun androidNdkDir(): String? =
    listOf("NDK_HOME", "ANDROID_NDK_HOME", "ANDROID_NDK_ROOT", "ANDROID_NDK_LATEST_HOME")
        .firstNotNullOfOrNull { name -> System.getenv(name)?.takeIf { it.isNotEmpty() } }

/** OpenSSL's Configure arguments for a jnigen target. */
fun opensslConfigureArgs(target: BuildTarget): List<String> {
    val args = mutableListOf<String>()
    args += when (target.os) {
        Os.MacOsX -> if (target.architecture == Architecture.ARM) "darwin64-arm64-cc" else "darwin64-x86_64-cc"
        Os.Linux -> if (target.architecture == Architecture.ARM) "linux-aarch64" else "linux-x86_64"
        Os.Windows -> "mingw64"
        Os.Android -> when (target.targetAndroidABI) {
            AndroidABI.ABI_ARM64_V8A -> "android-arm64"
            AndroidABI.ABI_ARMEABI_V7A -> "android-arm"
            AndroidABI.ABI_x86_64 -> "android-x86_64"
            AndroidABI.ABI_x86 -> "android-x86"
            else -> throw GradleException("No OpenSSL configuration for $target")
        }
        Os.IOS -> when {
            !isIosSimulator(target) -> "ios64-xcrun"
            target.architecture == Architecture.ARM -> "iossimulator-arm64-xcrun"
            else -> "iossimulator-x86_64-xcrun"
        }
        else -> throw GradleException("No OpenSSL configuration for $target")
    }
    if (target.os == Os.Android) args += "-D__ANDROID_API__=$androidMinApi"
    // jnigen's cross compilers, such as aarch64-linux-gnu-gcc, build OpenSSL too.
    if (target.compilerPrefix.isNotEmpty()) args += "--cross-compile-prefix=${target.compilerPrefix}"
    args += listOf(
        // Static libraries only, without the parts a QUIC endpoint never uses.
        "no-shared", "no-tests", "no-apps", "no-docs", "no-engine", "no-legacy", "no-comp", "no-dtls", "no-ssl3",
        // The code ends up in a shared library, and must not leak OpenSSL's
        // symbols to other copies of OpenSSL loaded in the same process.
        "-fPIC", "-fvisibility=hidden",
    )
    if (target.os == Os.MacOsX) args += "-mmacosx-version-min=${macMinVersion.getValue(target.architecture)}"
    if (target.os == Os.IOS) {
        args += (if (isIosSimulator(target)) "-mios-simulator-version-min=" else "-miphoneos-version-min=") + iosMinVersion
    }
    return args
}

jnigen {
    sharedLibName = nativeLibName

    all {
        val openssl = opensslInstallDir(this)
        headerDirs += arrayOf(
            "$ngtcp2SourceDir/lib/includes", "$ngtcp2SourceDir/lib",
            "$ngtcp2SourceDir/crypto/includes", "$ngtcp2SourceDir/crypto",
            "$openssl/include",
            "src/main/native",
        )
        cIncludes = arrayOf("$ngtcp2SourceDir/lib/*.c", "$ngtcp2SourceDir/crypto/shared.c", "$ngtcp2SourceDir/crypto/ossl/ossl.c")
        // libssl depends on libcrypto, so it comes first.
        libraries += arrayOf(file("$openssl/lib/libssl.a").absolutePath, file("$openssl/lib/libcrypto.a").absolutePath)

        // ngtcp2 is compiled into the JNI library, not linked as a DLL, and
        // its symbols stay private to it.
        val shared = arrayOf("-DNGTCP2_STATICLIB", "-fvisibility=hidden")
        cFlags += shared
        cppFlags += shared + "-std=c++17"
        // The hand-written native code, next to what jnigen generates from the Java sources.
        cppIncludes = arrayOf("src/main/native/*.cpp")

        when (os) {
            Os.MacOsX -> {
                // jnigen's macOS defaults pass a C++-only flag to the C compiler.
                cFlags += "-Wno-unused-command-line-argument"
                val minVersion = "-mmacosx-version-min=${macMinVersion.getValue(architecture)}"
                fun Array<String>.withMinVersion() =
                    map { if (it.startsWith("-mmacosx-version-min=")) minVersion else it }.toTypedArray()
                cFlags = cFlags.withMinVersion()
                cppFlags = cppFlags.withMinVersion()
                // Drops the parts of OpenSSL that nothing here calls, and exports
                // only the JNI functions. OpenSSL's assembly routines ignore
                // -fvisibility and would otherwise be visible to the whole process.
                linkerFlags = linkerFlags.withMinVersion() + arrayOf("-Wl,-dead_strip", "-Wl,-exported_symbol,_Java_*")
            }
            Os.Linux -> {
                libraries += arrayOf("-lpthread", "-ldl")
                // As on macOS: keep the symbols of the static libraries private.
                linkerFlags += "-Wl,--exclude-libs,ALL"
            }
            Os.Windows -> libraries += arrayOf("-lws2_32", "-lgdi32", "-lcrypt32", "-ladvapi32", "-luser32")
            Os.Android -> {
                // As on Linux: keep the symbols of the static libraries private.
                linkerFlags += "-Wl,--exclude-libs,ALL"
                // jnigen's template is for an Android no NDK builds for any longer, and names no C++ library, which
                // the native code here needs. Its copy goes inside the library, so that no second file has to ship.
                // It also leaves debugging symbols in, which make the library several times the size.
                androidApplicationMk += arrayOf(
                    "APP_PLATFORM := android-$androidMinApi", "APP_STL := c++_static", "APP_STRIP_MODE := --strip-unneeded",
                )
            }
            // As on macOS: only the JNI functions are exported from the framework, so that this copy of OpenSSL
            // stays apart from any other in the app.
            Os.IOS -> linkerFlags += arrayOf("-Wl,-dead_strip", "-Wl,-exported_symbol,_Java_*")
            else -> {}
        }

        // Stand-ins for the config.h that ngtcp2's own build would generate.
        if (os != Os.Windows) {
            cFlags += arrayOf("-DHAVE_ARPA_INET_H", "-DHAVE_NETINET_IN_H", "-DHAVE_UNISTD_H")
        }
    }

    addMac(x64, ARM)
    addMac(x64, x86)
    addLinux(x64, x86)
    addLinux(x64, ARM)
    addWindows(x64, x86)
    // What phones and tablets run, and what emulators on Intel machines do. 32-bit x86 is all but gone, and left out.
    addAndroid(AndroidABI.ABI_ARM64_V8A)
    addAndroid(AndroidABI.ABI_ARMEABI_V7A)
    addAndroid(AndroidABI.ABI_x86_64)
    // iPhones and iPads, and the simulators of both kinds of Mac. Together they make one framework.
    addIOS()

    robovm {
        minIOSVersion = iosMinVersion
        // The native code finds these by name, which RoboVM cannot see when it decides what to leave out of an app.
        forceLinkClasses(arrayOf("com.hirshi001.quicgdx.ngtcp2.**"))
    }
}

// Each native build needs the ngtcp2 sources and OpenSSL built for its target.
for (target in jnigen.targets) {
    val android = target.os == Os.Android
    val suffix = if (android) "${target.os.name}_${target.targetAndroidABI.abiString}"
        else "${target.os.name}_${target.architecture.displayName}${target.bitness.name}" +
            if (isIosSimulator(target)) "_Simulator" else ""
    val buildOpenssl = tasks.register<BuildOpenSsl>("buildOpenssl$suffix") {
        description = "Builds OpenSSL $opensslVersion static libraries for $target."
        tarball = downloadOpenssl.flatMap { it.destination }
        configureArgs = provider { opensslConfigureArgs(target) }
        installDir = layout.projectDirectory.dir(opensslInstallDir(target))
        if (android) {
            ndkDir = provider {
                androidNdkDir() ?: throw GradleException("Set NDK_HOME to the Android NDK's directory to build for Android.")
            }
        }
    }
    // jnigen builds iOS only as a whole, as its targets end up in one framework.
    val jnigenTasks = if (target.os == Os.IOS) listOf("jnigenBuildAllIOS")
        else listOf("jnigenBuild$suffix", "jnigenBuildAll${target.os.name}")
    for (jnigenTask in jnigenTasks) {
        tasks.named(jnigenTask) {
            dependsOn(extractNgtcp2, buildOpenssl)
        }
    }
}

tasks.test {
    // Tests run against natives built for the machine running the build.
    dependsOn("jnigenBuildHost", "jnigenPackageAllDesktop")
    systemProperty("quicgdx.ngtcp2.version", ngtcp2Version)
    systemProperty("quicgdx.openssl.version", opensslVersion)
    // Newer JDKs warn when a library is loaded without this.
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

// The natives jars hold ngtcp2 and OpenSSL in compiled form, so the notices their licences ask for go in with them.
// jnigen writes these jars itself, without a way to add files, so they are added once it has.
val noticeFiles = rootProject.files("LICENSE", "NOTICE", "THIRD-PARTY-NOTICES.md")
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

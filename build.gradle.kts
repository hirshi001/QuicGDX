// Shared configuration for every QuicGdx module. Module build files only
// declare their Java level and dependencies.

// Java language level per module. Client-side modules stay on Java 8 so they
// work with GWT, Android and RoboVM, like libGDX itself.
val javaRelease = mapOf(
    "core" to 8,
    "ngtcp2" to 8,
    "transport" to 8,
    "quicengine" to 8,
    "webtransport" to 8,
    "client" to 8,
    "web" to 8,
    "gwt" to 8,
    "teavm" to 11,
    "server" to 17,
    "netty" to 17,
    "smoke" to 8,
    "examples" to 17,
)

// Modules whose sources must ship inside the main jar, because the GWT
// compiler translates Java source, not bytecode.
val gwtSourceModules = setOf("core", "web", "gwt")

subprojects {
    apply(plugin = "java-library")
    apply(plugin = "maven-publish")

    val libs = rootProject.extensions.getByType<VersionCatalogsExtension>().named("libs")

    extensions.configure<BasePluginExtension> {
        archivesName = "quicgdx-${project.name}"
    }

    extensions.configure<JavaPluginExtension> {
        withSourcesJar()
        withJavadocJar()
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.release = javaRelease.getValue(project.name)
        // -options: newer JDKs warn that release 8 is deprecated.
        options.compilerArgs.addAll(listOf("-Xlint:all", "-Xlint:-options"))
    }

    tasks.withType<Javadoc>().configureEach {
        (options as StandardJavadocDocletOptions).addStringOption("Xdoclint:none", "-quiet")
        // javadoc errors out on a module that has no classes yet.
        onlyIf { task -> (task as Javadoc).source.files.any { it.name != "package-info.java" } }
    }

    if (project.name in gwtSourceModules) {
        tasks.named<Jar>("jar") {
            from(project.extensions.getByType<SourceSetContainer>()["main"].allJava)
            duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        }
    }

    dependencies {
        "testImplementation"(platform(libs.findLibrary("junit-bom").get()))
        "testImplementation"(libs.findLibrary("junit-jupiter").get())
        "testRuntimeOnly"(libs.findLibrary("junit-platform-launcher").get())
    }

    // With -Pquicgdx.prebuiltNatives, the natives jars already in place are used as they are and nothing native is built.
    // For a machine without the tools to build them, such as Windows, given jars that were built elsewhere.
    if (providers.gradleProperty("quicgdx.prebuiltNatives").isPresent) {
        tasks.matching { it.name.startsWith("jnigen") || it.name.startsWith("buildOpenssl") }.configureEach { enabled = false }
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        // Each module's tests get a temporary directory of their own. The loader copies a native library out of its jar
        // to the temporary directory the first time it is needed there, and two modules' tests starting at once and
        // sharing one would write the same file together: one then runs a library the other is still writing, which
        // crashes it. Ordering the tasks does not prevent that, as a task whose result comes from the build cache does
        // not run.
        val testTmp = layout.buildDirectory.dir("tmp/test-tmpdir")
        doFirst { testTmp.get().asFile.mkdirs() }
        systemProperty("java.io.tmpdir", testTmp.get().asFile.absolutePath)
    }

    // Every jar carries the licence and the notices that must go with it.
    tasks.withType<Jar>().configureEach {
        from(rootProject.files("LICENSE", "NOTICE", "THIRD-PARTY-NOTICES.md")) {
            into("META-INF")
        }
    }

    extensions.configure<PublishingExtension> {
        publications {
            create<MavenPublication>("maven") {
                artifactId = "quicgdx-${project.name}"
                from(components["java"])
                pom {
                    name = "QuicGDX ${project.name}"
                    description = "QUIC and WebTransport networking for libGDX."
                    url = "https://github.com/hirshi001/QuicGDX"
                    licenses {
                        license {
                            name = "The Apache License, Version 2.0"
                            url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                        }
                    }
                }
            }
        }
    }
}

val teavmCompiler by configurations.creating

dependencies {
    implementation(project(":server"))
    implementation(project(":client"))
    implementation(project(":teavm"))
    implementation(libs.teavm.jso)
    // The natives the engine runs on, built for this machine by the ngtcp2 module.
    runtimeOnly(files("../ngtcp2/build/jnigen/libs/quicgdx-ngtcp2-natives-desktop.jar"))
    // The transport's own natives, for receiving datagrams in batches.
    runtimeOnly(files("../transport/build/jnigen/libs/quicgdx-transport-natives-desktop.jar"))

    teavmCompiler(libs.teavm.cli)
}

tasks.withType<JavaCompile>().configureEach {
    // TeaVM's annotations refer to an annotation library that is not needed to use them.
    options.compilerArgs.add("-Xlint:-classfile")
}

// Examples are for reading and running, not for depending on.
tasks.withType<AbstractPublishToMaven>().configureEach {
    enabled = false
}

val runtime = the<SourceSetContainer>()["main"].runtimeClasspath
val natives = listOf(":ngtcp2:jnigenBuildHost", ":ngtcp2:jnigenPackageAllDesktop", ":transport:jnigenBuildHost", ":transport:jnigenPackageAllDesktop")

// Compiles the chat's browser client to JavaScript with TeaVM, and puts its page beside it.
val chatPageDir = layout.buildDirectory.dir("chat-page")
tasks.register<JavaExec>("chatPage") {
    group = "examples"
    description = "Compiles the chat example's browser client."
    dependsOn("classes")
    classpath = teavmCompiler
    mainClass.set("org.teavm.cli.TeaVMRunner")
    inputs.files(runtime)
    outputs.dir(chatPageDir)
    argumentProviders.add(CommandLineArgumentProvider {
        listOf("-t", "javascript", "-d", chatPageDir.get().asFile.path, "-p") +
            // The code to compile, and TeaVM's own versions of the Java class library for it to use.
            (runtime.files + teavmCompiler.files).filter { it.exists() }.map { it.path } +
            listOf("--", "com.hirshi001.quicgdx.examples.chat.BrowserChat")
    })
    doLast {
        project.copy {
            from("src/main/resources/chat-page")
            into(chatPageDir)
        }
    }
}

tasks.register<JavaExec>("chatServer") {
    group = "examples"
    description = "Runs the chat example's server. Arguments: [quicPort] [httpPort]."
    dependsOn(natives)
    dependsOn("chatPage")
    classpath = runtime
    mainClass.set("com.hirshi001.quicgdx.examples.chat.ChatServer")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    systemProperty("chat.page", chatPageDir.get().asFile.path)
}

tasks.register<JavaExec>("chatClient") {
    group = "examples"
    description = "Runs the chat example's desktop client. Arguments: certificateHash [name] [host] [port]."
    dependsOn(natives)
    classpath = runtime
    mainClass.set("com.hirshi001.quicgdx.examples.chat.DesktopChat")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    standardInput = System.`in`
}

val teavmCompiler by configurations.creating

dependencies {
    api(project(":web"))
    compileOnly(libs.teavm.jso)

    testImplementation(libs.teavm.jso)
    // The scenario the browser clients are tested with.
    testImplementation(testFixtures(project(":web")))
    teavmCompiler(libs.teavm.cli)
}

tasks.withType<JavaCompile>().configureEach {
    // TeaVM's annotations refer to an annotation library that is not needed to use them.
    options.compilerArgs.add("-Xlint:-classfile")
}

// Compiles the browser test page with TeaVM. It is served, and its results collected, by
// :server:browserClientTestServer.
val testClasspath = the<SourceSetContainer>()["test"].runtimeClasspath
val browserTestDir = layout.buildDirectory.dir("browser-test")
tasks.register<JavaExec>("browserTestCompile") {
    group = "verification"
    description = "Compiles the page that tests the TeaVM client in a browser."
    dependsOn("testClasses")
    classpath = teavmCompiler
    mainClass.set("org.teavm.cli.TeaVMRunner")
    inputs.files(testClasspath)
    outputs.dir(browserTestDir)
    argumentProviders.add(CommandLineArgumentProvider {
        listOf("-t", "javascript", "-d", browserTestDir.get().asFile.path, "-p") +
            // The code to compile, and TeaVM's own versions of the Java class library for it to use.
            (testClasspath.files + teavmCompiler.files).filter { it.exists() }.map { it.path } +
            listOf("--", "com.hirshi001.quicgdx.teavm.TeaVmBrowserTest")
    })
    doLast {
        project.copy {
            from("src/test/resources/browser-test")
            into(browserTestDir)
        }
    }
}

// The tests here are pages for a browser, not something this task can run.
tasks.test {
    failOnNoDiscoveredTests = false
}

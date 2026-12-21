val gwtCompiler by configurations.creating

dependencies {
    api(project(":web"))
    // Provided by the game's own html module.
    compileOnly(libs.gdx.backend.gwt)

    testImplementation(libs.gdx.backend.gwt)
    // The GWT compiler works from Java source, so it needs libGDX's as well as its classes.
    gwtCompiler(libs.gwt.dev)
    gwtCompiler(libs.gdx.backend.gwt)
    gwtCompiler(variantOf(libs.gdx.backend.gwt) { classifier("sources") })
    gwtCompiler(variantOf(libs.gdx) { classifier("sources") })
}

// The scenario the browser clients are tested with is shared, and lives with the code it tests.
the<SourceSetContainer>()["test"].java.srcDir("../web/src/test/java")

// Compiles the browser test page with GWT. It is served, and its results collected, by
// :server:browserClientTestServer.
val browserTestDir = layout.buildDirectory.dir("browser-test")
val gwtSources = files(
    "src/main/java", "src/main/resources", "src/test/java", "src/test/resources",
    "../web/src/main/java", "../web/src/main/resources", "../web/src/test/java",
    "../core/src/main/java", "../core/src/main/resources",
)
tasks.register<JavaExec>("browserTestCompile") {
    group = "verification"
    description = "Compiles the page that tests the GWT client in a browser."
    classpath = gwtSources + gwtCompiler
    mainClass.set("com.google.gwt.dev.Compiler")
    maxHeapSize = "2g"
    inputs.files(gwtSources)
    outputs.dir(browserTestDir)
    argumentProviders.add(CommandLineArgumentProvider {
        listOf("-war", browserTestDir.get().asFile.path, "-workDir", layout.buildDirectory.dir("gwt-work").get().asFile.path,
            "-strict", "-style", "PRETTY", "com.hirshi001.quicgdx.gwt.BrowserTest")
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

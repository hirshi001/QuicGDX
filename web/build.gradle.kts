plugins {
    `java-test-fixtures`
}

dependencies {
    api(project(":core"))
}

// The scenario the browser clients are tested with lives here, in src/testFixtures, with the code it tests. The gwt and
// teavm modules use it from there. Each source directory belongs to one module only: an IDE shows code as broken when
// one is shared.
(components["java"] as AdhocComponentWithVariants).apply {
    // It is for this build's tests, and not something to publish.
    withVariantsFromConfiguration(configurations["testFixturesApiElements"]) { skip() }
    withVariantsFromConfiguration(configurations["testFixturesRuntimeElements"]) { skip() }
}

// The tests here are pages for a browser, not something this task can run.
tasks.test {
    failOnNoDiscoveredTests = false
}

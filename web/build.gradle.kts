dependencies {
    api(project(":core"))
}

// The tests here are pages for a browser, not something this task can run.
tasks.test {
    failOnNoDiscoveredTests = false
}

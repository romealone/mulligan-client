// Root build: shared conventions for every module.
// Core modules deliberately have zero external dependencies so the rules of the
// project (protocol, deck parsing, token grouping, layout) can be built and
// checked anywhere, including offline.

subprojects {
    apply(plugin = "java-library")

    group = "dev.mulligan"
    version = "0.1.0-SNAPSHOT"

    tasks.withType<JavaCompile>().configureEach {
        options.release.set(21)
        options.encoding = "UTF-8"
        options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
    }

    // Dependency-free self tests: each module may ship a
    // dev.mulligan.<module>.SelfTest main class under src/test/java.
    // Swap for JUnit once a networked build environment is set up (see docs/ROADMAP.md).
    val sourceSets = the<SourceSetContainer>()
    val selfTest = tasks.register<JavaExec>("selfTest") {
        group = "verification"
        description = "Runs this module's dependency-free self tests."
        classpath = sourceSets["test"].runtimeClasspath
        mainClass.set("dev.mulligan." + project.name.replace("-", "") + ".SelfTest")
        enableAssertions = true
        onlyIf { project.file("src/test/java").exists() }
    }
    tasks.named("check") { dependsOn(selfTest) }
}

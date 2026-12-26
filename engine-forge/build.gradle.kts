// Forge adapter. Compiles against the prebuilt Forge release in third_party/forge-app
// (see README.md); included in the build only when that jar is present.
dependencies {
    api(project(":host"))
    compileOnly(files(rootProject.file("third_party/forge-app/forge-gui-mobile-dev-2.0.16-jar-with-dependencies.jar")))
}
// Forge's own API produces raw-type and deprecation warnings we cannot fix from here.
tasks.withType<JavaCompile>().configureEach { options.compilerArgs.remove("-Werror") }

// One Forge class carried as a patch (see PATCHES.md), and the checks that run against the engine.
the<SourceSetContainer>()["main"].java.srcDirs("src/patched/java", "src/check/java")

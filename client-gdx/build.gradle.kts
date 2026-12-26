// The game window. libGDX comes from the jar bundled with the Forge release until Maven
// Central is reachable; included in the build only when that jar is present.
dependencies {
    api(project(":host"))
    api(project(":client-core"))
    api(project(":deckio"))
    compileOnly(files(rootProject.file("third_party/forge-app/forge-gui-mobile-dev-2.0.16-jar-with-dependencies.jar")))
}
tasks.withType<JavaCompile>().configureEach { options.compilerArgs.remove("-Werror") }

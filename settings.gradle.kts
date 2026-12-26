rootProject.name = "mulligan"

// Dependency-free modules: build and self-test offline with only a JDK 21 + Gradle.
include("protocol", "deckio", "engine-api", "host", "client-core", "server")

// Modules that need Forge and libGDX. Both come from the prebuilt Forge release unpacked
// by setup.bat / setup.sh, so these are included only once that has been done.
if (file("third_party/forge-app/forge-gui-mobile-dev-2.0.16-jar-with-dependencies.jar").exists()) {
    include("engine-forge", "client-gdx", "app")
}


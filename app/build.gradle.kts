// Composition root: the only module that knows both the client and the engine adapter.
dependencies {
    implementation(project(":client-gdx"))
    implementation(project(":engine-forge"))
    compileOnly(files(rootProject.file("third_party/forge-app/forge-gui-mobile-dev-2.0.16-jar-with-dependencies.jar")))
}
tasks.withType<JavaCompile>().configureEach { options.compilerArgs.remove("-Werror") }

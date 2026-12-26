// The game host: owns a match, talks protocol to clients, asks the engine for everything else.
// Runs in three places with the same code: inside the client (solo), inside a player's client
// (hosted table), and headless in a container (dedicated table).
dependencies {
    api(project(":engine-api"))
}

dependencies {
    testImplementation(project(":server"))   // the relay, for the join-by-code self test
}

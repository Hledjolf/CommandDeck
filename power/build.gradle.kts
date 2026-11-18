// Power ratings: Game Tactics Analysis's power scale, ported to run in the game. Its API (hledjolf.power.api) and
// the method and tables (hledjolf.power). Plain Java with no CommandDeck classes, so it can move into a mod of its
// own by changing one dependency line in each consumer. Compiled for Java 17, like core.
tasks.withType<JavaCompile> { options.release.set(17) }

dependencies {
    // The test vectors are JSON; the condition library's reader parses them.
    "testImplementation"(project(":conditions"))
}

// The shared event bus: its API (hledjolf.events.api) and the bus itself (hledjolf.events). Plain Java with no
// CommandDeck classes, so it can move into a mod of its own by changing one dependency line in each consumer. It
// reads payloads with the condition library's JSON and schema subset, and deed kinds from its registries.
tasks.withType<JavaCompile> { options.release.set(17) }

dependencies {
    "implementation"(project(":conditions"))
}

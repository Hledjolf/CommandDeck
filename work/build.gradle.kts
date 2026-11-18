// The shared work slicer: its API (hledjolf.work.api) and the scheduler (hledjolf.work). Plain Java with no
// CommandDeck classes, so it can move into a mod of its own by changing one dependency line in each consumer.
// Scheduler and Entry keep to the portable subset (one world's scheduling is single-threaded); WorkService is
// the part that may be called from any thread. Compiled for Java 17, like core.
tasks.withType<JavaCompile> { options.release.set(17) }

dependencies {
    // The shared cases are JSON; the condition library's reader parses them.
    "testImplementation"(project(":conditions"))
}

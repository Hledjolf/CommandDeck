// The shared content loader: one loader for every engine's content (kits, quests, effects, spells, command sidecars). An
// engine registers its format and gets its entries with ids, server overrides, references between mods, its own check and the
// power check done. Its API (hledjolf.loader.api) and the engine (hledjolf.loader). Plain Java with no CommandDeck classes and
// no game classes; the game adapter lists the mods and reads the files. Compiled for Java 17, like core.
tasks.withType<JavaCompile> { options.release.set(17) }

dependencies {
    // JSON.
    "implementation"(project(":conditions"))
    // The power check on what an entry grants.
    "implementation"(project(":power"))
}

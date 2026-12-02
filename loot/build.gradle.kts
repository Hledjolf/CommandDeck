// Loot rules: one engine changes what drops, and every mod gives it rules (gate, scale, add, swap). Its API
// (hledjolf.loot.api) and the core (hledjolf.loot): the rule model, the order, the arithmetic, rolling drop lists in
// a neutral shape, and the odds. Plain Java with no CommandDeck classes and no game classes; the game adapter
// supplies the hooks, the game's drop lists and the zone. Compiled for Java 17, like core.
tasks.withType<JavaCompile> { options.release.set(17) }

// The shared cases run against the condition library's fake world, from its tests.
evaluationDependsOn(":conditions")

dependencies {
    // `when` conditions, block selectors and the item_tag and entity_tag registries.
    "implementation"(project(":conditions"))
    // The power check on what the rules add.
    "implementation"(project(":power"))
    // The scale's bonuses: loot's own scale rules plus every other contribution to its two kinds.
    "implementation"(project(":bonus"))
    "testImplementation"(rootProject.project(":conditions").extensions.getByType<SourceSetContainer>()["test"].output)
}

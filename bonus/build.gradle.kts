// Bonuses: kinds a reading mod defines, contributions from rules and providers that any mod or server file adds, and
// one way of adding them up (groups, one sum, one curve, a cap), with a breakdown and a fingerprint. Its API
// (hledjolf.bonus.api) and the engine (hledjolf.bonus). Plain Java with no CommandDeck classes and no game classes; the
// loot rules' scale is its first reader. Compiled for Java 17, like core.
tasks.withType<JavaCompile> { options.release.set(17) }

// The shared cases run against the condition library's fake world, from its tests.
evaluationDependsOn(":conditions")

dependencies {
    // `when` conditions.
    "implementation"(project(":conditions"))
    "testImplementation"(rootProject.project(":conditions").extensions.getByType<SourceSetContainer>()["test"].output)
}

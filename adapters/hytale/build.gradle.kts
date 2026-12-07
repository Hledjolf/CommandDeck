// The Hytale plugin. The server jar is the API: compile-only, never bundled.
// The game-agnostic core is merged into the plugin jar, so server owners install a single file.
val hytaleServerJar = (findProperty("hytaleServerJar") as String?)
    ?: "${System.getenv("APPDATA")}/Hytale/install/release/package/game/latest/Server/HytaleServer.jar"

dependencies {
    "implementation"(project(":conditions"))
    "implementation"(project(":work"))
    "implementation"(project(":events"))
    "implementation"(project(":power"))
    "implementation"(project(":bonus"))
    "implementation"(project(":loot"))
    "implementation"(project(":loader"))
    "implementation"(project(":core"))
    "implementation"(project(":window"))
    "implementation"(project(":jvm"))
    "compileOnly"(files(hytaleServerJar))
    "testImplementation"(files(hytaleServerJar))
}

// The manifest says the whole version (1.3.0+dev.110 in a dev build): Hytale ignores what follows "+", so
// mods that need ">=1.3.0" load with it (a "-dev" build ranked below the release; measured 2026-11-10). The jar's
// file name says the same (jarVersion, from the root build).
val manifestVersion = rootProject.version.toString()
tasks.named<ProcessResources>("processResources") {
    inputs.property("version", manifestVersion)
    filesMatching("manifest.json") { expand("version" to manifestVersion) }
}

tasks.named<Jar>("jar") {
    archiveBaseName.set("CommandDeck")
    archiveVersion.set(rootProject.extra["jarVersion"] as String)
    // The dev build record (build.json: version, commit, dirty, built), from the root build. Not in a release: the task is
    // skipped there, and the file its last dev build left would go in all the same (1.3.1 to 1.4.1 had one; HM-061, SC-047).
    if (!(rootProject.extra["isReleaseBuild"] as Boolean)) from(rootProject.tasks.named("buildRecord"))
    destinationDirectory.set(rootProject.layout.buildDirectory.dir("mods"))
    from(project(":conditions").extensions.getByType<SourceSetContainer>()["main"].output)
    from(project(":work").extensions.getByType<SourceSetContainer>()["main"].output)
    from(project(":events").extensions.getByType<SourceSetContainer>()["main"].output)
    from(project(":power").extensions.getByType<SourceSetContainer>()["main"].output)
    from(project(":bonus").extensions.getByType<SourceSetContainer>()["main"].output)
    from(project(":loot").extensions.getByType<SourceSetContainer>()["main"].output)
    from(project(":loader").extensions.getByType<SourceSetContainer>()["main"].output)
    from(project(":core").extensions.getByType<SourceSetContainer>()["main"].output)
    from(project(":window").extensions.getByType<SourceSetContainer>()["main"].output)
    from(project(":jvm").extensions.getByType<SourceSetContainer>()["main"].output)
    if (rootProject.file("LICENSE").exists()) from(rootProject.file("LICENSE"))
}

// Server classes such as AbstractCommand need the game's log manager before they load, as on a real server.
tasks.withType<Test> {
    systemProperty("java.util.logging.manager", "com.hypixel.hytale.logger.backend.HytaleLogManager")
}

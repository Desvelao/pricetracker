pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "pricetracker"
include(
    ":core:domain",
    ":core:data",
    ":app",
)

// synckit (the sync core) is used from its sibling checkout through a composite build: SYNCKIT_DIR, else
// ../../synckit (next to this repo) or ../synckit. Only the `sync` flavour depends on it.
val synckitDir: File = listOfNotNull(System.getenv("SYNCKIT_DIR"), "../../synckit", "../synckit")
    .map { file(it) }
    .firstOrNull { it.resolve("settings.gradle.kts").isFile }
    ?: error("synckit not found: clone it next to this repo (../synckit) or set SYNCKIT_DIR")
includeBuild(synckitDir)

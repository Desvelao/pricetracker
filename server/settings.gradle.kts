pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { mavenCentral() }
}
rootProject.name = "pricetracker-server"

// synckit is used from its sibling checkout (composite build): SYNCKIT_DIR, else ../synckit or ../../synckit.
// The server build needs no Android SDK: pass -Psynckit.android=false (the Makefile and the Dockerfile do) so
// synckit skips its Android module.
val synckitDir: File = listOfNotNull(System.getenv("SYNCKIT_DIR"), "../synckit", "../../synckit")
    .map { file(it) }
    .firstOrNull { it.resolve("settings.gradle.kts").isFile }
    ?: error("synckit not found: clone it next to this repo (../synckit) or set SYNCKIT_DIR")
includeBuild(synckitDir)

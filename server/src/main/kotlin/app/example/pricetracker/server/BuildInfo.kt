package app.example.pricetracker.server

import java.util.Properties

/** Build facts baked in by the `buildInfo` Gradle task (server/build.gradle.kts). */
object BuildInfo {
    /** APP_VERSION_NAME at build time, "dev" when it was not set. */
    val VERSION: String by lazy {
        val props = Properties()
        BuildInfo::class.java.classLoader.getResourceAsStream("pricetracker-build.properties")?.use(props::load)
        props.getProperty("version")?.trim()?.takeIf { it.isNotEmpty() } ?: "dev"
    }
}

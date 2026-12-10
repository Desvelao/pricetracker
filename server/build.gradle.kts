// The PriceTracker sync server: an app server on synckit-server (../synckit, composite build).
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

kotlin { jvmToolchain(17) }

// The version the web pages show (branding): APP_VERSION_NAME as a Gradle property or environment variable, the
// same name the Android release uses; "dev" when unset. Baked into pricetracker-build.properties.
val appVersion: Provider<String> = providers.gradleProperty("APP_VERSION_NAME")
    .orElse(providers.environmentVariable("APP_VERSION_NAME"))
    .orElse("dev")
val buildInfo = tasks.register("buildInfo") {
    val version = appVersion
    val out = layout.buildDirectory.dir("generated/buildinfo")
    inputs.property("version", version)
    outputs.dir(out)
    doLast { out.get().file("pricetracker-build.properties").asFile.writeText("version=${version.get()}\n") }
}
sourceSets.main { resources.srcDir(buildInfo) }

application {
    mainClass.set("app.example.pricetracker.server.MainKt")
    applicationName = "pricetracker-server"
}

dependencies {
    implementation(libs.synckit.server)
    implementation(libs.serialization.json)

    testImplementation(kotlin("test"))
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.client.content.negotiation)
    testImplementation(libs.ktor.serialization.json)
    testImplementation(libs.postgresql)
}

tasks.test {
    useJUnitPlatform()
    // Every test resets the one test database.
    maxParallelForks = 1
}

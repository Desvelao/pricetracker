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
include(":protocol")
project(":protocol").projectDir = file("../shared/protocol")

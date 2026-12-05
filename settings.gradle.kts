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
        // JitPack last, for every group, so libadb-android and everything it needs (spake2-android) can be found
        maven { url = uri("https://jitpack.io") }
    }
}
rootProject.name = "SolMacro"
include(":app")

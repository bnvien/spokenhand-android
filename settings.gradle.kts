pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "Airhand"
// ":app" is an early prototype and not part of every copy.
for (part in listOf("app", "lab", "phone")) if (file("$part/build.gradle.kts").isFile) include(":$part")

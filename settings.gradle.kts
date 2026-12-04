pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "reading-app"
include(":app")
include(":core:model", ":core:epub", ":core:text", ":core:srs", ":core:ai")
include(":data", ":ui")
include(":feature:reader", ":feature:review", ":feature:stats", ":feature:settings", ":feature:tutor")

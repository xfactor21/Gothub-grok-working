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
rootProject.name = "xide"
include(":app")

gradle.buildFinished {
    failure?.let {
        val msg = generateSequence(it) { e -> e.cause }
            .joinToString(" <- ") { e -> "${e.javaClass.simpleName}: ${e.message}" }
            .replace("\n", " ")
            .take(900)
        println("::error::xIDE build failed: $msg")
    }
}

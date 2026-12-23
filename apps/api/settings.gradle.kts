// Dependencies and plugins come from Google's copy of Maven Central first. Maven Central itself is used only when the
// copy lacks a file, because it answers 429 to GitHub's shared runners (decision 136). Every dependency and plugin
// file is checked against gradle/verification-metadata.xml, so neither source can swap one.
pluginManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "MavenCentralMirror" }
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "MavenCentralMirror" }
        mavenCentral()
    }
}

rootProject.name = "openclub-api"

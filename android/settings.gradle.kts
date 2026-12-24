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
        exclusiveContent {
            forRepository {
                maven("https://jitpack.io")
            }
            filter {
                includeGroupByRegex("com\\.github\\.holepunchto\\..*")
            }
        }
        val qvacMavenDir = settingsDir.resolve(".qvac-maven")
        maven {
            url = qvacMavenDir.toURI()
        }
    }
}

rootProject.name = "SalkAndroid"
include(":salk-core")
include(":app")

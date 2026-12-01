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
        providers.gradleProperty("pumpingSecurePreviewRepository").orNull?.let { root ->
            exclusiveContent {
                forRepository { maven { url = uri(root) } }
                filter {
                    includeVersion("us.voidpoint.arqs", "arqs-e2ee-core", "0.2.0-dev.2")
                    includeVersion("us.voidpoint.arqs", "arqs-e2ee-android", "0.2.0-dev.2")
                }
            }
        }
        providers.gradleProperty("pumpingArqsRepository").orNull?.let { root ->
            exclusiveContent {
                forRepository { maven { url = uri(root) } }
                filter { includeVersion("us.voidpoint.arqs", "arqs-kotlin", "0.1.1") }
            }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "Pumping"

include(":app")

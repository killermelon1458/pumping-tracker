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
                    includeVersion("us.voidpoint.arqs", "arqs-e2ee-core", "0.1.0-dev")
                    includeVersion("us.voidpoint.arqs", "arqs-e2ee-android", "0.1.0-dev")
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

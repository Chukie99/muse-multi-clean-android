pluginManagement {
    repositories {
        maven { url = uri("file:///home/hatch/workspace/builds/local-maven/") }
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven { url = uri("file:///home/hatch/workspace/builds/local-maven/") }
    }
}
rootProject.name = "MuseMulti"
include(":app")

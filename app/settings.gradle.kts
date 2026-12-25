pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = "unomaps"
include(":androidApp", ":plugin-api", ":plugin-sample")

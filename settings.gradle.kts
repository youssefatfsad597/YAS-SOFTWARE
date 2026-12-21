pluginManagement {
    repositories {
        // Canonical sources FIRST. This is an Azure (centralus) GitHub-hosted runner,
        // not a China-based network, so there is zero rate-limit benefit from Aliyun here
        // -- and Aliyun returning a transient 502 on the AGP classpath artifact
        // (com.android.tools.utp:android-device-provider-gradle-proto:31.5.2) is exactly
        // what broke the build: Gradle treats a server error as a definitive answer from
        // that repo and does NOT fall through to the next one, it just aborts resolution.
        // Putting the real repos first means Aliyun is never even queried for a module
        // that resolves fine from Google / Maven Central / the Plugin Portal.
        google()
        mavenCentral()
        gradlePluginPortal()

        // Aliyun mirrors kept as a genuine last-resort fallback only (e.g. if a runner
        // really is rate-limited), scoped so they're never hit for modules already
        // covered above.
        maven("https://maven.aliyun.com/repository/gradle-plugin") {
            content { includeGroupByRegex(".*") }
            mavenContent { releasesOnly() }
        }
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/central")
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/central")
    }
}
rootProject.name = "YasSoftware"
include(":app")

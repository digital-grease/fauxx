// Top-level build file where you can add configuration options common to all sub-projects/modules.

// Dependency locking. Every resolvable configuration in every project is pinned in
// <project>/gradle.lockfile, and the plugin classpath in buildscript-gradle.lockfile.
// After changing a dependency or plugin version, refresh the locks with:
//   ./gradlew lockDependencies --write-locks
buildscript {
    configurations.classpath {
        resolutionStrategy.activateDependencyLocking()
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.ksp) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.kover) apply false
}

allprojects {
    dependencyLocking {
        lockAllConfigurations()
        // kotlin-stdlib-common 2.x is an empty shim (no files, depends only on the locked
        // kotlin-stdlib). Gradle leaves it out of some lock entries but still validates it,
        // which fails builds, so it is excluded.
        ignoredDependencies.add("org.jetbrains.kotlin:kotlin-stdlib-common")
    }
}

tasks.register("lockDependencies") {
    group = "help"
    description = "Resolves every configuration in every project. Run with --write-locks to refresh the lockfiles."
    dependsOn(allprojects.map { if (it == rootProject) ":dependencies" else "${it.path}:dependencies" })
}

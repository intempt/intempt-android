// Shared by :app and :push, applied from both build scripts. Anything on releaseRuntimeClasspath
// is written into that module's published pom, so a test library there reaches every consumer.
// Matching by name as well as group: the repo's own test libraries (kotlinx-coroutines-test,
// core-testing, kotlin-test, mockk, truth, hamcrest) live outside the androidx.test/junit groups.

tasks.register("verifyReleaseRuntimeHasNoTestLibs") {
    description = "Fails if the release runtime classpath contains a test library."
    group = "verification"
    val releaseRuntime = configurations.named("releaseRuntimeClasspath")

    doLast {
        val testGroups =
            Regex("""androidx\.test(\..*)?|junit|org\.junit(\..*)?|org\.mockito(\..*)?|org\.robolectric(\..*)?|io\.mockk|com\.google\.truth|org\.hamcrest|ch\.qos\.logback""")
        val testNames =
            Regex("""kotlin-test(-.*)?|.*-test(-.*)?|.*-testing|truth|mockk(-.*)?|hamcrest(-.*)?""")
        val offenders =
            releaseRuntime.get().incoming.resolutionResult.allComponents
                .mapNotNull { it.moduleVersion }
                .filter { testGroups.matches(it.group) || testNames.matches(it.name) }
                .map { "${it.group}:${it.name}:${it.version}" }
                .distinct()
                .sorted()
        check(offenders.isEmpty()) {
            "Test libraries on releaseRuntimeClasspath, which the published pom would carry:\n  " +
                offenders.joinToString("\n  ") +
                "\nDeclare them as testImplementation or androidTestImplementation instead."
        }
        logger.lifecycle("${project.path}:verifyReleaseRuntimeHasNoTestLibs: no test library on releaseRuntimeClasspath.")
    }
}

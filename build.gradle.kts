import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType

plugins {
    kotlin("multiplatform") version "2.3.20"
}

group = "io.github.dandidev.sshc"
version = "0.1.0"

repositories {
    mavenCentral()
}

kotlin {
    linuxX64("native") {
        compilations.getByName("main").cinterops {
            val libssh by creating {
                definitionFile.set(project.file("src/nativeInterop/cinterop/libssh.def"))
                packageName("libssh")
            }
            val shutdownsignal by creating {
                definitionFile.set(project.file("src/nativeInterop/cinterop/shutdownsignal.def"))
                packageName("shutdownsignal")
            }
        }
        binaries {
            executable {
                entryPoint = "io.github.dandidev.sshc.main"
            }
            // Built from the test sources for TestClient, and optimized so that it doesn't limit what it measures.
            executable("load", listOf(NativeBuildType.RELEASE)) {
                compilation = compilations.getByName("test")
                entryPoint = "io.github.dandidev.sshc.load.main"
            }
        }
    }

    sourceSets {
        nativeMain.dependencies {
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        }
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

val functionalTests = "*FunctionalTest*"
// What users see in a real terminal: needs tmux and rlwrap on the machine.
val screenTests = "*ScreenTest*"

tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach {
    filter.excludeTestsMatching(functionalTests)
    filter.excludeTestsMatching(screenTests)
}

tasks.register<Exec>("functionalTest") {
    group = "verification"
    description = "Runs end-to-end tests against the real server binary."
    dependsOn("linkDebugTestNative", "linkDebugExecutableNative")
    environment("SSHC_BINARY", layout.buildDirectory.file("bin/native/debugExecutable/sshc.kexe").get().asFile.path)
    commandLine(layout.buildDirectory.file("bin/native/debugTest/test.kexe").get().asFile.path, "--ktest_filter=$functionalTests")
}

// The screen tests need these on the machine; a missing one is a failure, not a skip.
val screenTestTools = listOf("tmux", "rlwrap", "ssh", "ssh-keygen")

fun isOnPath(tool: String): Boolean =
    System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, tool).canExecute() }

tasks.register<Exec>("screenTest") {
    group = "verification"
    description = "Runs typing scenarios in real terminals (tmux), with ssh -T and rlwrap, and checks the screens."
    dependsOn("linkDebugTestNative", "linkDebugExecutableNative")
    environment("SSHC_BINARY", layout.buildDirectory.file("bin/native/debugExecutable/sshc.kexe").get().asFile.path)
    commandLine(layout.buildDirectory.file("bin/native/debugTest/test.kexe").get().asFile.path, "--ktest_filter=$screenTests")
    doFirst {
        val missing = screenTestTools.filterNot(::isOnPath)
        if (missing.isNotEmpty()) throw GradleException("screen tests need ${missing.joinToString()} installed")
    }
}

// The task's own functional or screen tests, named by -Pfilter=<ktest filter>; without it, nothing runs.
val taskTestFilter = providers.gradleProperty("filter")

tasks.register<Exec>("taskTest") {
    group = "verification"
    description = "Runs the functional or screen tests that -Pfilter=<ktest filter> names, for the task at hand."
    dependsOn("linkDebugTestNative", "linkDebugExecutableNative")
    onlyIf("a filter is given") { taskTestFilter.isPresent }
    environment("SSHC_BINARY", layout.buildDirectory.file("bin/native/debugExecutable/sshc.kexe").get().asFile.path)
    commandLine(layout.buildDirectory.file("bin/native/debugTest/test.kexe").get().asFile.path, "--ktest_filter=${taskTestFilter.getOrElse("")}")
    mustRunAfter("allTests")
}

tasks.register<Exec>("hookTest") {
    group = "verification"
    description = "Checks which test level the Claude Code hook runs for each command, without running one."
    commandLine("scripts/test-check-level.sh")
}

// Test levels, defined only here: scripts/verify.sh <level> runs <level>Check, and .claude/hooks/check-level.sh
// decides which level a command needs. A new level is one more task here and a rule in the hook.
tasks.register("quickCheck") {
    group = "verification"
    description = "Before each commit: compile, unit tests, and the task's own tests named by -Pfilter."
    dependsOn("assemble", "allTests", "hookTest", "taskTest")
}

tasks.register("fullCheck") {
    group = "verification"
    description = "Before a pull request: every layer, unit, functional and screen tests."
    dependsOn("assemble", "allTests", "hookTest", "functionalTest", "screenTest")
}

tasks.named("functionalTest") { mustRunAfter("allTests") }
tasks.named("screenTest") { mustRunAfter("functionalTest") }

// As many runs as CLAUDE.md requires before a new or changed functional test is accepted.
val defaultRepeatRuns = 10
val minRepeatRuns = 1

tasks.register("repeatFunctionalTest") {
    group = "verification"
    description = "Repeats functional tests and prints only a summary: -Pruns=<count> -Pfilter=<ktest filter>."
    dependsOn("linkDebugTestNative", "linkDebugExecutableNative")
    // Not cached: a repeat exists to run again, even when nothing has changed.
    outputs.upToDateWhen { false }

    val runs = providers.gradleProperty("runs").map(String::toInt).getOrElse(defaultRepeatRuns)
    val filter = providers.gradleProperty("filter").getOrElse(functionalTests)
    val testBinary = layout.buildDirectory.file("bin/native/debugTest/test.kexe").get().asFile
    val serverBinary = layout.buildDirectory.file("bin/native/debugExecutable/sshc.kexe").get().asFile
    val logDirectory = layout.buildDirectory.dir("reports/repeatFunctionalTest").get().asFile

    doLast {
        // No runs would prove nothing, yet look like a success.
        if (runs < minRepeatRuns) throw GradleException("runs must be at least $minRepeatRuns, got $runs")
        val failedTest = Regex("""\[  FAILED  ] (.+) \(\d+ ms\)""")
        val passedTests = Regex("""\[  PASSED  ] (\d+) tests?""")
        logDirectory.deleteRecursively()
        logDirectory.mkdirs()

        var failedRuns = 0
        var testsPerRun = 0
        for (run in 1..runs) {
            val log = logDirectory.resolve("run-$run.log")
            val process = ProcessBuilder(testBinary.path, "--ktest_filter=$filter")
                .redirectErrorStream(true)
                .redirectOutput(log)
                .apply { environment()["SSHC_BINARY"] = serverBinary.path }
                .start()
            val exitCode = process.waitFor()
            val output = log.readText()
            val passed = passedTests.find(output)?.groupValues?.get(1)?.toInt() ?: 0
            testsPerRun = maxOf(testsPerRun, passed)
            // A filter that matches nothing also exits with 0, but it proves nothing.
            if (exitCode != 0 || passed == 0) {
                failedRuns++
                val failed = failedTest.findAll(output).map { it.groupValues[1] }.toList()
                println("run $run FAILED: exit=$exitCode tests=$failed log=${log.path}")
            } else {
                log.delete()
            }
        }
        println("repeatFunctionalTest: filter=$filter tests=$testsPerRun pass=${runs - failedRuns} fail=$failedRuns")
        if (failedRuns > 0) throw GradleException("$failedRuns of $runs runs failed")
    }
}

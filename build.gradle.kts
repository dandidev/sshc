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
            val shutdownsignal by creating {
                definitionFile.set(project.file("src/nativeInterop/cinterop/shutdownsignal.def"))
                packageName("shutdownsignal")
            }
        }
        // For the tests only, so the server has none of it.
        compilations.getByName("test").cinterops {
            val spawn by creating {
                definitionFile.set(project.file("src/nativeInterop/cinterop/spawn.def"))
                packageName("spawn")
            }
        }
        binaries {
            executable {
                entryPoint = "io.github.dandidev.sshc.main"
                // The allocator's page in KiB, 128 by default, which left the heap mostly empty: docs/load-run.md.
                binaryOption("fixedBlockPageSize", "16")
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
            implementation(project(":chat"))
            implementation(project(":terminal"))
            implementation(project(":ssh"))
            implementation(project(":log"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        }
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

// The program's tests put fakes behind SshApi and ChatApi. What a fake replaces is internal to those modules, so the
// test compilation is their friend, as it is the program's own already: the modules show nothing more for it.
tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile>("compileTestKotlinNative") {
    val klibs = listOf(project to "sshc", project(":ssh") to "ssh", project(":chat") to "chat")
        .map { (owner, name) -> owner.layout.buildDirectory.dir("classes/kotlin/native/main/klib/$name").get().asFile }
    compilerOptions.freeCompilerArgs.addAll("-friend-modules", klibs.joinToString(File.pathSeparator))
}

val functionalTests = "*FunctionalTest*"
// What users see in a real terminal: needs tmux and rlwrap on the machine.
val screenTests = "*ScreenTest*"

tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach {
    filter.excludeTestsMatching(functionalTests)
    filter.excludeTestsMatching(screenTests)
}

val serverBinary = layout.buildDirectory.file("bin/native/debugExecutable/sshc.kexe")
val testBinary = layout.buildDirectory.file("bin/native/debugTest/test.kexe")

// Runs the group again only when what it tests has changed, as Gradle does for the unit tests: it compares
// the declared inputs with those of the last run that passed, which leaves a mark behind.
fun Exec.runOnlyWhenInputsChange() {
    val passed = layout.buildDirectory.file("test-passed/$name")
    outputs.file(passed)
    doLast { passed.get().asFile.writeText("passed\n") }
}

tasks.register<Exec>("functionalTest") {
    group = "verification"
    description = "Runs end-to-end tests against the real server binary."
    dependsOn("linkDebugTestNative", "linkDebugExecutableNative")
    inputs.files(testBinary, serverBinary)
    environment("SSHC_BINARY", serverBinary.get().asFile.path)
    commandLine(testBinary.get().asFile.path, "--ktest_filter=$functionalTests")
    runOnlyWhenInputsChange()
}

// The screen tests need these on the machine; a missing one is a failure, not a skip.
val screenTestTools = listOf("tmux", "rlwrap", "ssh", "ssh-keygen")

fun isOnPath(tool: String): Boolean =
    System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, tool).canExecute() }

tasks.register<Exec>("screenTest") {
    group = "verification"
    description = "Runs typing scenarios in real terminals (tmux), with ssh -T and rlwrap, and checks the screens."
    dependsOn("linkDebugTestNative", "linkDebugExecutableNative")
    inputs.files(testBinary, serverBinary)
    environment("SSHC_BINARY", serverBinary.get().asFile.path)
    commandLine(testBinary.get().asFile.path, "--ktest_filter=$screenTests")
    runOnlyWhenInputsChange()
    doFirst {
        val missing = screenTestTools.filterNot(::isOnPath)
        if (missing.isNotEmpty()) throw GradleException("screen tests need ${missing.joinToString()} installed")
    }
}

tasks.register<Exec>("checkTest") {
    group = "verification"
    description = "Checks which group scripts/check.sh runs for each event, and when the git hooks send one."
    inputs.files("scripts/check.sh", "scripts/test-check.sh", fileTree(".githooks"))
    commandLine("scripts/test-check.sh")
    runOnlyWhenInputsChange()
}

// libssh's bindings reach the app through the ssh module, so the compiler doesn't stop the app from calling
// libssh; this does. Test code may: TestClient is an SSH client of its own.
val libsshUse = Regex("""\blibssh\.(ssh_|SSH_)|^import libssh\.""", RegexOption.MULTILINE)

tasks.register("checkLibsshBoundary") {
    group = "verification"
    description = "Fails if the main code of the root project uses libssh, which only the ssh module may call."
    val sources = fileTree("src/nativeMain/kotlin")
    inputs.files(sources)
    doLast {
        val offenders = sources.files.filter { libsshUse.containsMatchIn(it.readText()) }
        if (offenders.isNotEmpty()) {
            throw GradleException("only the ssh module may use libssh: ${offenders.joinToString { it.name }}")
        }
    }
}

// The groups that scripts/check.sh runs for an event; when each event comes is up to the git hooks.
tasks.register("quickCheck") {
    group = "verification"
    description = "Compile and unit tests."
    dependsOn("assemble", "allTests", ":text:allTests", ":terminal:allTests", ":chat:allTests", ":ssh:allTests", ":log:allTests", "checkTest", "checkLibsshBoundary")
}

tasks.register("fullCheck") {
    group = "verification"
    description = "Compile, unit, functional and screen tests."
    dependsOn("assemble", "allTests", ":text:allTests", ":terminal:allTests", ":chat:allTests", ":ssh:allTests", ":log:allTests", "checkTest", "checkLibsshBoundary", "functionalTest", "screenTest")
}

// Once per clone: git never runs hooks that came with a clone until they are turned on.
tasks.register<Exec>("installGitHooks") {
    group = "build setup"
    description = "Turns on the git hooks in .githooks, which send the COMMIT and PUSH events to scripts/check.sh."
    commandLine("git", "config", "core.hooksPath", ".githooks")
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
            val process = ProcessBuilder(testBinary.get().asFile.path, "--ktest_filter=$filter")
                .redirectErrorStream(true)
                .redirectOutput(log)
                .apply { environment()["SSHC_BINARY"] = serverBinary.get().asFile.path }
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

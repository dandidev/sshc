import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType

plugins {
    kotlin("multiplatform") version "2.3.20"
}

group = "io.github.dandidev.sshc"
version = "0.1.0"

repositories {
    mavenCentral()
}

val arm64 = providers.gradleProperty("arm64").isPresent
val armSysroot = layout.buildDirectory.dir("arm64-sysroot").get().asFile.path

kotlin {
    linuxX64("native") {
        val mainCompilation = compilations.getByName("main")
        mainCompilation.cinterops {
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
        // What only a node needs, so that sshclub-standalone holds no Raft and no link: it sees the main code, not the other way.
        val clusterCompilation = this.compilations.create("cluster") {
            associateWith(mainCompilation)
            defaultSourceSet.kotlin.srcDir("src/clusterMain/kotlin")
            // The main code's own cinterop is part of its compilation, so the node's program has to link it too.
            cinterops {
                val shutdownsignal by creating {
                    definitionFile.set(project.file("src/nativeInterop/cinterop/shutdownsignal.def"))
                    packageName("shutdownsignal")
                }
            }
            defaultSourceSet.dependencies {
                implementation(project(":raft"))
                implementation(project(":link"))
                implementation(project(":node"))
            }
        }
        compilations.getByName("test").associateWith(clusterCompilation)
        binaries {
            executable("standalone") {
                baseName = "sshclub-standalone"
                entryPoint = "io.github.dandidev.sshc.main"
                // The allocator's page in KiB, 128 by default, which left the heap mostly empty: docs/load-run.md.
                binaryOption("fixedBlockPageSize", "16")
            }
            executable("node") {
                baseName = "sshclub-node"
                compilation = clusterCompilation
                entryPoint = "io.github.dandidev.sshc.cluster.main"
                binaryOption("fixedBlockPageSize", "16")
            }
            // Built from the test sources for TestClient, and optimized so that it doesn't limit what it measures.
            executable("load", listOf(NativeBuildType.RELEASE)) {
                compilation = compilations.getByName("test")
                entryPoint = "io.github.dandidev.sshc.load.main"
            }
        }
    }

    if (arm64) {
        // For the Raspberry Pi 3 and the like, linked against the libraries that the sysroot stage of Dockerfile.arm64 builds (scripts/arm64-images.sh).
        linuxArm64("arm") {
            val armMain = compilations.getByName("main")
            armMain.cinterops {
                val shutdownsignal by creating {
                    definitionFile.set(project.file("src/nativeInterop/cinterop/shutdownsignal.def"))
                    packageName("shutdownsignal")
                }
            }
            val armCluster = this.compilations.create("cluster") {
                associateWith(armMain)
                defaultSourceSet.kotlin.srcDir("src/clusterMain/kotlin")
                defaultSourceSet.dependencies {
                    implementation(project(":raft"))
                    implementation(project(":link"))
                    implementation(project(":node"))
                }
                cinterops {
                    val shutdownsignal by creating {
                        definitionFile.set(project.file("src/nativeInterop/cinterop/shutdownsignal.def"))
                        packageName("shutdownsignal")
                    }
                }
            }
            binaries {
                executable("standalone") {
                    baseName = "sshclub-standalone"
                    entryPoint = "io.github.dandidev.sshc.main"
                    linkerOpts("-L$armSysroot/lib")
                    binaryOption("fixedBlockPageSize", "16")
                }
                executable("node") {
                    baseName = "sshclub-node"
                    compilation = armCluster
                    entryPoint = "io.github.dandidev.sshc.cluster.main"
                    linkerOpts("-L$armSysroot/lib")
                    binaryOption("fixedBlockPageSize", "16")
                }
            }
        }
    }

    sourceSets {
        if (arm64) getByName("armMain").dependsOn(getByName("nativeMain"))
        nativeMain.dependencies {
            implementation(project(":club"))
            implementation(project(":node"))
            implementation(project(":screen"))
            implementation(project(":text"))
            implementation(project(":ssh"))
            implementation(project(":log"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        }
        nativeTest.dependencies {
            implementation(kotlin("test"))
            implementation(project(":raft"))
            implementation(project(":link"))
            implementation(project(":node"))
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

val serverBinary = layout.buildDirectory.file("bin/native/standaloneDebugExecutable/sshclub-standalone.kexe")
val nodeBinary = layout.buildDirectory.file("bin/native/nodeDebugExecutable/sshclub-node.kexe")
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
    dependsOn("linkDebugTestNative", "linkStandaloneDebugExecutableNative", "linkNodeDebugExecutableNative")
    inputs.files(testBinary, serverBinary, nodeBinary)
    environment("SSHC_BINARY", serverBinary.get().asFile.path)
    environment("SSHC_NODE_BINARY", nodeBinary.get().asFile.path)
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
    dependsOn("linkDebugTestNative", "linkStandaloneDebugExecutableNative", "linkNodeDebugExecutableNative")
    inputs.files(testBinary, serverBinary, nodeBinary)
    environment("SSHC_BINARY", serverBinary.get().asFile.path)
    environment("SSHC_NODE_BINARY", nodeBinary.get().asFile.path)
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

// What the main code of the root project must not use, though the compiler lets it: a module's dependencies reach
// whoever uses the module, so libssh's bindings come through ssh and terminal through screen. Test code may use
// libssh: TestClient is an SSH client of its own.
val forbiddenInProgram = mapOf(
    "libssh, which only the ssh module may use" to Regex("""\blibssh\.(ssh_|SSH_)|^import libssh\.""", RegexOption.MULTILINE),
    "terminal, which only the screen module may use" to Regex("""\bio\.github\.dandidev\.sshc\.terminal\b"""),
    "libsodium, which only the link module may use" to Regex("""\blibsodium\.(sodium_|crypto_|randombytes_)|^import libsodium\.""", RegexOption.MULTILINE),
    "the raft and link modules, which only the node's code in src/clusterMain may use" to Regex("""\bio\.github\.dandidev\.sshc\.(raft|link)\b"""),
    "libraft, which only the raft module may use" to Regex("""\blibraft\.(raft_|RAFT_)|^import libraft\.""", RegexOption.MULTILINE),
)

tasks.register("checkModuleBoundary") {
    group = "verification"
    description = "Fails if the main code of the root project uses what only a module below it may use."
    val sources = fileTree("src/nativeMain/kotlin")
    inputs.files(sources)
    doLast {
        val offences = forbiddenInProgram.flatMap { (what, use) ->
            sources.files.filter { use.containsMatchIn(it.readText()) }.map { "${it.name} uses $what" }
        }
        if (offences.isNotEmpty()) throw GradleException(offences.joinToString("; "))
    }
}

// The groups that scripts/check.sh runs for an event; when each event comes is up to the git hooks.
tasks.register("quickCheck") {
    group = "verification"
    description = "Compile and unit tests."
    dependsOn("assemble", "allTests", ":text:allTests", ":terminal:allTests", ":club:allTests", ":screen:allTests", ":ssh:allTests", ":log:allTests", ":raft:allTests", ":link:allTests", ":codec:allTests", ":node:allTests", "checkTest", "checkModuleBoundary")
}

tasks.register("fullCheck") {
    group = "verification"
    description = "Compile, unit, functional and screen tests."
    dependsOn("assemble", "allTests", ":text:allTests", ":terminal:allTests", ":club:allTests", ":screen:allTests", ":ssh:allTests", ":log:allTests", ":raft:allTests", ":link:allTests", ":codec:allTests", ":node:allTests", "checkTest", "checkModuleBoundary", "functionalTest", "screenTest")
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
    dependsOn("linkDebugTestNative", "linkStandaloneDebugExecutableNative", "linkNodeDebugExecutableNative")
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
                .apply {
                    environment()["SSHC_BINARY"] = serverBinary.get().asFile.path
                    environment()["SSHC_NODE_BINARY"] = nodeBinary.get().asFile.path
                }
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

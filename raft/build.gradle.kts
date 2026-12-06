// The decisions of Raft, behind one contract, and the only module that sees libraft: it is given what happens (time
// passing, a message, a command, a write that is done) and says what is to be done (what to write, what to send, what
// to apply). It writes no disk and uses no network. What others may use is its contract, described in README.md, and
// the compiler keeps everything else internal.
plugins {
    kotlin("multiplatform")
}

repositories {
    mavenCentral()
}

kotlin {
    // Every declaration says whether it's part of the contract, so nothing becomes public by accident.
    explicitApi()

    linuxX64("native") {
        compilations.getByName("main").cinterops {
            val libraft by creating {
                definitionFile.set(project.file("src/nativeInterop/cinterop/libraft.def"))
                packageName("libraft")
            }
        }
    }

    sourceSets {
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

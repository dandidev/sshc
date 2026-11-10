// The chat: its rooms, users and commands. It knows nothing about SSH; for how text looks on a screen it uses
// the module terminal. What others may use is its contract, described in README.md.
plugins {
    kotlin("multiplatform")
}

repositories {
    mavenCentral()
}

kotlin {
    // Every declaration says whether it's part of the contract, so nothing becomes public by accident.
    explicitApi()

    linuxX64("native")

    sourceSets {
        nativeMain.dependencies {
            implementation(project(":terminal"))
        }
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

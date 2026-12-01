// One person's screen and keyboard: bytes in, finished lines out; text in, shown above the line being typed.
// It knows nothing about the chat or SSH; what may be shown is the rule of the module text. What others may use
// is its contract, described in README.md.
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
            implementation(project(":text"))
        }
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

// The chat: its rooms, users and commands, and how they look in a terminal. It knows nothing about SSH,
// so it depends on no other module; what others may use is its contract, described in README.md.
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
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

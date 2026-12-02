// The chat: its rooms, users and commands. It knows nothing about SSH or screens; for which names may be shown it
// uses the module text. What others may use is its contract, described in README.md.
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
            // The nick a person wants crosses this module's contract, so whoever uses it sees it.
            api(project(":text"))
        }
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

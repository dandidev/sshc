// Everything one person sees and types: the words and colors for what happens in the chat, on a terminal of their
// own. It knows nothing about SSH or the program; it shows the chat's data through the module terminal. What others
// may use is its contract, described in README.md.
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
            // The chat's data crosses this module's contract, so whoever uses it sees them.
            api(project(":chat"))
            implementation(project(":terminal"))
        }
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

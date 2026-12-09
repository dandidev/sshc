// Everything one person sees and types: the words and colors for what happens in the club, on a terminal of their
// own. It knows nothing about SSH or the program; it shows the club's data through the module terminal. What others
// may use is its contract, described in README.md.
plugins {
    kotlin("multiplatform")
}

repositories {
    mavenCentral()
}

val arm64 = providers.gradleProperty("arm64").isPresent

kotlin {
    // Every declaration says whether it's part of the contract, so nothing becomes public by accident.
    explicitApi()

    linuxX64("native")
    // For the Raspberry Pi 3 and the like (scripts/arm64-images.sh).
    if (arm64) linuxArm64("arm")

    sourceSets {
        if (arm64) {
            getByName("armMain").dependsOn(getByName("nativeMain"))
            getByName("armTest").dependsOn(getByName("nativeTest"))
        }
        nativeMain.dependencies {
            // The club's data crosses this module's contract, so whoever uses it sees them.
            api(project(":club"))
            implementation(project(":terminal"))
        }
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

// The club: its rooms, users and commands. It knows nothing about SSH or screens; for which names may be shown it
// uses the module text. What others may use is its contract, described in README.md.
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
            // The nick a person wants crosses this module's contract, so whoever uses it sees it.
            api(project(":text"))
            api(project(":node"))
            implementation(project(":codec"))
        }
        nativeTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

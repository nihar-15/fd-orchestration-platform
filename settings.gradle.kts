plugins {
    // Automatically downloads a matching JDK when the local machine does not have
    // the Java 21 toolchain installed. This is what makes the build work out of the
    // box on macOS, Windows and GitHub Codespaces without a manual JDK install.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "fd-orchestration-platform"

include(
    "fd-orchestrator-service",
    "fd-bank-simulator"
)

plugins {
    id("org.springframework.boot") version "3.5.16" apply false
    id("io.spring.dependency-management") version "1.1.7" apply false
    java
}

allprojects {
    group = "com.fdplatform"
    version = "1.0.0-SNAPSHOT"

    repositories {
        mavenCentral()
    }
}

subprojects {
    apply(plugin = "java")

    extensions.configure<JavaPluginExtension> {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(21))
        }
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
    }

    tasks.withType<Test> {
        useJUnitPlatform()

        // Keep test output readable and identical on every OS / CI runner.
        testLogging {
            events("passed", "skipped", "failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.SHORT
            showStandardStreams = false
        }

        // Timing-sensitive tests (read timeouts, circuit breaker windows) are far
        // more stable when they do not compete with each other for CPU.
        maxParallelForks = 1

        // UTC everywhere so timestamp assertions behave the same on every machine.
        systemProperty("user.timezone", "UTC")
        systemProperty("file.encoding", "UTF-8")
    }
}

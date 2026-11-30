plugins {
    id("org.springframework.boot")
    id("io.spring.dependency-management")
}

/*
 * An isolated source set for the true cross-service end-to-end tests.
 *
 * These tests boot the *real*, untouched fd-bank-simulator on a random port and
 * drive the Deposit Service against it over real HTTP. They live in their own
 * source set so that the bank simulator (and its Spring Security / springdoc
 * dependencies) never leak onto the normal unit/integration test classpath.
 */
val e2eTest: SourceSet by sourceSets.creating {
    compileClasspath += sourceSets["main"].output
    runtimeClasspath += sourceSets["main"].output
}

val e2eTestImplementation: Configuration by configurations.getting {
    extendsFrom(configurations["testImplementation"])
}
configurations["e2eTestRuntimeOnly"].extendsFrom(configurations["testRuntimeOnly"])

dependencies {

    // REST APIs
    implementation("org.springframework.boot:spring-boot-starter-web")

    // Validation
    implementation("org.springframework.boot:spring-boot-starter-validation")

    // Health checks
    implementation("org.springframework.boot:spring-boot-starter-actuator")

    // Required by resilience4j-spring-boot3 for its aspects / auto-configuration
    implementation("org.springframework.boot:spring-boot-starter-aop")

    // Apache HttpClient 5 backs Spring RestClient. It is used instead of the
    // JDK default because it reports connect failures and read timeouts as
    // *distinct* exception types, which the BankConnector relies on to decide
    // between "never reached the bank" and "outcome unknown".
    implementation("org.apache.httpcomponents.client5:httpclient5")

    // Circuit breaker
    implementation("io.github.resilience4j:resilience4j-spring-boot3:2.3.0")

    // Interactive API docs (same version the bank simulator uses)
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:2.8.14")

    // Testing
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    // Standalone (shaded) WireMock: no Jetty/Jackson conflicts with Spring Boot.
    testImplementation("org.wiremock:wiremock-standalone:3.13.2")

    // End-to-end tests additionally need the real bank simulator.
    e2eTestImplementation(project(":fd-bank-simulator"))
}

val e2eTestTask = tasks.register<Test>("e2eTest") {
    description = "Runs end-to-end tests against the real fd-bank-simulator over HTTP."
    group = "verification"
    testClassesDirs = e2eTest.output.classesDirs

    /*
     * Order matters here, which is why the classpath is assembled by hand.
     *
     * The bank simulator jar ships its own application.yaml at the classpath
     * root. Spring Boot resolves "classpath:/application.yaml" to the FIRST
     * match, so if that jar came first the orchestrator would silently boot on
     * the bank's configuration and fail to bind fdplatform.bank.*.
     *
     * Putting the main output ahead of the dependency jars keeps the real
     * production configuration - including the 2 second read timeout these
     * tests depend on - in force.
     */
    classpath = e2eTest.output +
            sourceSets["main"].output +
            configurations["e2eTestRuntimeClasspath"]

    shouldRunAfter(tasks.named("test"))
}

tasks.named("check") {
    dependsOn(e2eTestTask)
}

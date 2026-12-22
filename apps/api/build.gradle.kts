plugins {
    kotlin("jvm") version "2.5.0"
    application
    // Build-time checks only, never shipped (owner decision 130, 2026-12-22): formatting (rules in .editorconfig) and
    // static analysis (rules in detekt.yml). Both free, MIT and Apache-2.0. CI runs `ktlintCheck detekt`.
    id("org.jlleitschuh.gradle.ktlint") version "15.0.1"
    id("io.gitlab.arturbosch.detekt") version "1.23.8"
}

group = "org.openclub"
version = "0.1.0"

repositories {
    mavenCentral()
}

val ktorVersion = "3.6.3"
val jooqVersion = "3.21.10"
val flywayVersion = "13.15.0"

dependencies {
    implementation("io.ktor:ktor-server-core:$ktorVersion")
    implementation("io.ktor:ktor-server-netty:$ktorVersion")
    implementation("org.jooq:jooq:$jooqVersion")
    // Logging (owner-approved 2026-11-27): failures reach the server log; see src/main/resources/logback.xml.
    implementation("ch.qos.logback:logback-classic:1.6.10")
    implementation("org.flywaydb:flyway-core:$flywayVersion")
    implementation("org.flywaydb:flyway-database-postgresql:$flywayVersion")
    implementation("org.postgresql:postgresql:42.7.15")
    implementation("com.zaxxer:HikariCP:7.1.0")
    implementation("com.nimbusds:oauth2-oidc-sdk:11.39.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    // SMTP for email notifications (OpenAPI 1.19.0, ADR-0008 addendum 23): the Jakarta Mail implementation.
    implementation("org.eclipse.angus:angus-mail:2.0.5")
    // Swiss QR bills for fees (OpenAPI 1.26.0, ADR-0008 addendum 30): MIT; brings Apache PDFBox 3 (Apache-2.0) and
    // Nayuki's QR code generator (MIT) for its own PDF output.
    implementation("net.codecrete.qrbill:qrbill-generator:3.4.0")

    testImplementation("io.ktor:ktor-server-test-host:$ktorVersion")
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
    // Owner-approved 2026-11-28, tests only (never shipped): every JSON response in the API tests is checked against
    // its operation's schema in docs/contracts/openapi-v1.yaml (ContractCheck.kt). Apache-2.0, free.
    testImplementation("com.networknt:json-schema-validator:1.5.9")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.3")
}

kotlin {
    jvmToolchain(21)
}

// A new compiler warning, in production or test code, fails the build instead of piling up unseen (static analysis
// without a new dependency).
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions.allWarningsAsErrors.set(true)
}

application {
    mainClass.set("org.openclub.api.MainKt")
}

tasks.test {
    useJUnitPlatform()
    // Print the assertion message of a failing test in CI, not only its location.
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
    // Integration tests depend on the live PostgreSQL service, which is not a task
    // input: never restore their result from the build cache, always run them.
    outputs.cacheIf("PostgreSQL-backed tests must always execute") { false }
    // One test JVM, classes one after another: the tests share one database, and some (retention cleanup,
    // notifications) act on every row, not only their own. Parallel test classes would break them quietly.
    maxParallelForks = 1
    // The tests' "today" is the club's default zone, like the app's; ClubTimeZoneTest covers other zones.
    systemProperty("user.timezone", "Europe/Zurich")
    // The contract the responses are checked against (ContractCheck.kt).
    inputs.file("../../docs/contracts/openapi-v1.yaml")
    systemProperty("openclub.contract", file("../../docs/contracts/openapi-v1.yaml").absolutePath)
    // Which operations answered with a 2xx in some test; CI checks every contract operation is there.
    val coverage = layout.buildDirectory.file("contract-coverage.txt").get().asFile
    systemProperty("openclub.contractCoverage", coverage.absolutePath)
    doFirst { coverage.delete() }
}

tasks.register<JavaExec>("bootstrapFirstClub") {
    group = "application"
    description = "Operator-only, one-time setup of the sole club and first administrator."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("org.openclub.api.club.BootstrapCliKt")
}

tasks.register<JavaExec>("showAuditTrail") {
    group = "application"
    description = "Read-only operator command: print the audit trail (newest first), optionally filtered."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("org.openclub.api.database.AuditTrailCliKt")
}

tasks.register<JavaExec>("exportMember") {
    group = "application"
    description = "Restricted operator-only JSON export of one member's stored data for a verified request."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("org.openclub.api.members.MemberExportCliKt")
}

tasks.register<JavaExec>("generatePushKeys") {
    group = "application"
    description = "Operator command: print a new VAPID key pair for push notifications (OpenAPI 1.33.0)."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("org.openclub.api.notifications.PushKeysCliKt")
}

tasks.register<JavaExec>("eraseMember") {
    group = "application"
    description = "Restricted operator-only permanent erasure of one archived member after a verified request."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("org.openclub.api.members.MemberErasureCliKt")
}

tasks.register<JavaExec>("recoverSoleAdmin") {
    group = "application"
    description = "Restricted operator-only rebind of the sole administrator after login loss."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("org.openclub.api.club.AdminRecoveryCliKt")
}

// Downloads the plugins and every dependency without compiling, so the API image keeps them in a layer of their own
// (Dockerfile) and a source change does not download them again.
tasks.register("resolveDependencies") {
    doLast {
        // Every main configuration Gradle can resolve (the Kotlin compiler and its plugins included); not the tests' or
        // the code checks', which the image does not need.
        val unneeded = listOf("test", "ktlint", "detekt")
        configurations.filter { it.isCanBeResolved && unneeded.none { name -> it.name.contains(name, ignoreCase = true) } }.forEach { it.resolve() }
    }
}

ktlint {
    version.set("1.8.0")
}

detekt {
    config.setFrom("detekt.yml")
    buildUponDefaultConfig = true
    // Findings that existed when detekt was added. New code must pass; shrink this file, never add to it.
    baseline = file("detekt-baseline.xml")
    source.setFrom("src/main/kotlin", "src/test/kotlin")
}

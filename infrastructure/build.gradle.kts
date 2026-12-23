import org.springframework.boot.gradle.tasks.bundling.BootJar

val springBootVersion = rootProject.extra["springBootVersion"] as String
val jacksonVersion = rootProject.extra["jacksonVersion"] as String
val slackSdkVersion = rootProject.extra["slackSdkVersion"] as String
val lz4JavaVersion = rootProject.extra["lz4JavaVersion"] as String
val snappyJavaVersion = rootProject.extra["snappyJavaVersion"] as String

tasks.named<BootJar>("bootJar") {
    enabled = false
}

tasks.named<Jar>("jar") {
    enabled = true
}

tasks.test {
    // MigratedSchemaValidationTest reads a database Gradle cannot see: a run that names one always executes.
    val migratedSchema = providers.environmentVariable("MIGRATED_SCHEMA_JDBC_URL")
    outputs.upToDateWhen { !migratedSchema.isPresent }
    outputs.cacheIf { !migratedSchema.isPresent }
}

dependencies {
    implementation(platform("org.springframework.boot:spring-boot-dependencies:$springBootVersion"))
    testImplementation(platform("org.springframework.boot:spring-boot-dependencies:$springBootVersion"))
    testFixturesImplementation(platform("org.springframework.boot:spring-boot-dependencies:$springBootVersion"))

    implementation(project(":domain"))
    implementation("org.springframework:spring-web")

    api(platform("tools.jackson:jackson-bom:$jacksonVersion"))
    implementation("tools.jackson.module:jackson-module-kotlin")

    api("org.springframework.boot:spring-boot-starter-kafka")
    constraints {
        api("at.yawk.lz4:lz4-java:$lz4JavaVersion") {
            because("kafka-clients 4.4.0 brings lz4-java 1.11.2; GHSA-mcr4-qmvw-px4g covers <= 1.11.3")
        }
        api("org.xerial.snappy:snappy-java:$snappyJavaVersion") {
            because("kafka-clients 4.4.0 brings snappy-java 1.1.10.7; GHSA-gwq9-9ffj-mvrv covers <= 1.1.10.8")
        }
    }
    implementation("com.slack.api:slack-api-model:$slackSdkVersion")
    implementation("com.slack.api:slack-api-client:$slackSdkVersion")
    implementation("com.slack.api:slack-app-backend:$slackSdkVersion")
    api("org.springframework.boot:spring-boot-starter-data-jpa")

    runtimeOnly("org.mariadb.jdbc:mariadb-java-client")
    testRuntimeOnly("com.h2database:h2")

    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
    testImplementation("org.springframework.boot:spring-boot-starter-kafka-test")

    testImplementation(testFixtures(project(":domain")))
    testFixturesImplementation(testFixtures(project(":domain")))
    testFixturesApi("ch.qos.logback:logback-classic")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("io.kotest:kotest-extensions-spring")
}

allOpen {
    annotation("jakarta.persistence.Entity")
    annotation("jakarta.persistence.MappedSuperclass")
    annotation("jakarta.persistence.Embeddable")
}

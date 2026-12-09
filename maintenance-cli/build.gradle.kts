// Candidate M2 (#194): Spring Boot + JdbcClient. Flyway is called from command code, never by auto-configuration.
// Spring Batch arm (#194): status file mode runs as a Batch job; core only, configured by StatusBatchConfig.
plugins {
    alias(libs.plugins.spring.boot)
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-jackson")
    implementation("org.springframework.batch:spring-batch-core")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation(platform(libs.aws.sdk.bom))
    implementation("software.amazon.awssdk:s3") {
        exclude(group = "software.amazon.awssdk", module = "apache-client")
        exclude(group = "software.amazon.awssdk", module = "apache5-client")
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    implementation("software.amazon.awssdk:url-connection-client")
    runtimeOnly("org.postgresql:postgresql")

    compileOnly(platform(libs.spring.boot.dependencies))
    compileOnly("org.projectlombok:lombok")
    annotationProcessor(platform(libs.spring.boot.dependencies))
    annotationProcessor("org.projectlombok:lombok")

    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.postgresql:postgresql")
    testImplementation("tools.jackson.core:jackson-databind")
    testImplementation(platform(libs.aws.sdk.bom))
    testImplementation("software.amazon.awssdk:s3") {
        exclude(group = "software.amazon.awssdk", module = "apache-client")
        exclude(group = "software.amazon.awssdk", module = "apache5-client")
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    testImplementation("software.amazon.awssdk:url-connection-client")
}

tasks.named<Test>("test") {
    // The suite runs the candidate's executable jar as a child process; deploy SQL and migrations come from the checkout.
    dependsOn(tasks.matching { it.name == "bootJar" })
    systemProperty("doclens.maint.jar", layout.buildDirectory.file("libs/maintenance-cli.jar").get().asFile.absolutePath)
    systemProperty("doclens.repoRoot", rootDir.absolutePath)
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    // The suite and the measurement pick the jar by this fixed name.
    archiveFileName = "maintenance-cli.jar"
}

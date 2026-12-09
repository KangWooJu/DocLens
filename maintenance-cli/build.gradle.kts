// Experiment base (#194): the shared black-box suite only. Each candidate branch adds its main code and dependencies.

dependencies {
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

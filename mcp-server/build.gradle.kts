plugins {
    alias(libs.plugins.spring.boot)
}

springBoot {
    buildInfo()
}

dependencies {
    implementation(project(":knowledge-core"))
    implementation(project(":embedding-onnx"))
    implementation("org.springframework.boot:spring-boot-starter")
    implementation(libs.mcp.core)
    implementation(libs.mcp.json.jackson3)
    implementation(platform(libs.aws.sdk.bom))
    // Pack update: S3 sync client with the JDK URLConnection HTTP client only
    implementation("software.amazon.awssdk:s3") {
        exclude(group = "software.amazon.awssdk", module = "apache-client")
        exclude(group = "software.amazon.awssdk", module = "apache5-client")
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    implementation("software.amazon.awssdk:url-connection-client")

    compileOnly(platform(libs.spring.boot.dependencies))
    compileOnly("org.projectlombok:lombok")
    annotationProcessor(platform(libs.spring.boot.dependencies))
    annotationProcessor("org.projectlombok:lombok")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation(testFixtures(project(":knowledge-core")))
    testImplementation(testFixtures(project(":embedding-onnx")))
    testImplementation(libs.archunit.junit5)
}

tasks.named<Test>("test") {
    // The STDIO process test starts the server as a child JVM with this classpath.
    val runtimeClasspath = sourceSets["main"].runtimeClasspath
    inputs.files(runtimeClasspath)
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Ddoclens.test.serverClasspath=" + runtimeClasspath.asPath)
    })
    systemProperty(
        "doclens.log.dir",
        layout.buildDirectory.dir("test-logs").get().asFile.absolutePath
    )
    // SkillFileTests reads the repository's skills; a skill-only change reruns the tests.
    val skillsDir = rootProject.layout.projectDirectory.dir("skills")
    inputs.dir(skillsDir)
        .withPropertyName("skills")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty(
        "doclens.skillsDir",
        skillsDir.asFile.absolutePath
    )
}

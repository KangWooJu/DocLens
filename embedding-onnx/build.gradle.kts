// ONNX Runtime + DJL tokenizer adapter for the knowledge-core TextEmbedder contract.
// Only pipeline and mcp-server depend on it, so the native libraries stay out of the other modules.
plugins {
    `java-library`
    `java-test-fixtures`
}

dependencies {
    api(project(":knowledge-core"))
    implementation(libs.onnxruntime)
    implementation(libs.djl.tokenizers)
    implementation("tools.jackson.core:jackson-databind")
    testImplementation(testFixtures(project(":knowledge-core")))
    testImplementation(platform(libs.spring.boot.dependencies))
    testImplementation("tools.jackson.core:jackson-databind")
}

tasks.named<Test>("test") {
    // The native extraction test starts a child JVM on the test runtime classpath.
    val testClasspath = sourceSets["test"].runtimeClasspath
    inputs.files(testClasspath)
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Ddoclens.test.embeddingClasspath=" + testClasspath.asPath)
    })
}

plugins {
    `java-library`
    `java-test-fixtures`
}

dependencies {
    implementation(libs.sqlite.jdbc)
    implementation("tools.jackson.core:jackson-databind")

    testFixturesImplementation(platform(libs.spring.boot.dependencies))
    testFixturesImplementation("tools.jackson.core:jackson-databind")

    testImplementation(libs.archunit.junit5)
}

// Phase 9 synthetic Packs from test fixtures, never packaged; relative paths resolve from the invoking directory.
tasks.register<JavaExec>("p9SynthPacks") {
    description = "Writes synthetic Packs into a Pack cache, or --verify a source round trip."
    classpath = sourceSets["testFixtures"].runtimeClasspath
    mainClass = "io.github.kangwooju.doclens.core.pack.fixture.SyntheticPacks"
    workingDir = gradle.startParameter.currentDir
}

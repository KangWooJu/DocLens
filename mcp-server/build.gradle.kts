import com.github.jk1.license.LicenseReportExtension
import com.github.jk1.license.ProjectData
import com.github.jk1.license.filter.DependencyFilter
import com.github.jk1.license.filter.SpdxLicenseBundleNormalizer
import com.github.jk1.license.render.ReportRenderer

plugins {
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.license.report)
}

// Writes POM <licenses> (SPDX ids after normalization) per module, one row per license, for tools/third_party_notices.py.
class PomLicensesRenderer : ReportRenderer {

    override fun render(data: ProjectData) {
        val rows = data
            .allDependencies
            .flatMap { module ->
                val licenses = module
                    .poms
                    .flatMap { it.licenses }
                    .map { (it.name ?: "") to (it.url ?: "") }
                    .distinct()
                    .ifEmpty { listOf("" to "") }
                licenses.map { (spdx, url) ->
                    listOf("${module.group}:${module.name}", module.version, spdx.trim(), url.trim())
                        .joinToString("\t")
                }
            }
            .sorted()
        File((data.extension as LicenseReportExtension).absoluteOutputDir, "pom-licenses.tsv")
            .writeText(rows.joinToString("\n", postfix = "\n"))
    }
}

// The bootJar adds the jarmode tools jar outside runtimeClasspath; resolved here only for its POM license.
configurations.create("bootJarTools") {
    isTransitive = false
}

licenseReport {
    projects = arrayOf(project)
    configurations = arrayOf("runtimeClasspath", "bootJarTools")
    excludeBoms = true
    renderers = arrayOf<ReportRenderer>(PomLicensesRenderer())
    filters = arrayOf<DependencyFilter>(SpdxLicenseBundleNormalizer())
}

springBoot {
    buildInfo()
}

// Apache-2.0 4(d): DocLens LICENSE and NOTICE and the committed third-party notices travel in the jar.
// A release regenerates THIRD_PARTY_NOTICES.md (tools/third_party_notices.py) and commits it before the jar is built.
tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    metaInf {
        from(rootProject.layout.projectDirectory) {
            include("LICENSE", "NOTICE", "THIRD_PARTY_NOTICES.md")
        }
    }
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

    "bootJarTools"("org.springframework.boot:spring-boot-jarmode-tools:${libs.versions.spring.boot.get()}")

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
    // SkillFileTests reads the plugin's skills; a skill-only change reruns the tests.
    val skillsDir = rootProject.layout.projectDirectory.dir("plugin/skills")
    inputs.dir(skillsDir)
        .withPropertyName("skills")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty(
        "doclens.skillsDir",
        skillsDir.asFile.absolutePath
    )
}

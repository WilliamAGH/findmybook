import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.jvm.toolchain.JvmVendorSpec

plugins {
    java
    id("org.springframework.boot") version "4.0.9"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "net.findmybook"
version = "0.1.1-SNAPSHOT"

val toolchainJavaVersion = 25
val targetRelease = 25

springBoot {
    mainClass.set("net.findmybook.FindmybookApplication")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(toolchainJavaVersion))
        vendor.set(JvmVendorSpec.ADOPTIUM)
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(targetRelease)
    options.compilerArgs.add("--enable-preview")
    options.compilerArgs.add("-Xlint:deprecation")
    options.compilerArgs.add("-Xlint:unchecked")
}

val toolchains = project.extensions.getByType(JavaToolchainService::class)

tasks.withType<Test>().configureEach {
    javaLauncher.set(
        toolchains.launcherFor {
            languageVersion.set(JavaLanguageVersion.of(toolchainJavaVersion))
        }
    )
    jvmArgs("--enable-preview")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    jvmArgs("-Djdk.attach.allowAttachSelf=true")
    jvmArgs("-XX:+EnableDynamicAgentLoading")
    jvmArgs("-Dmockito.mock-maker=subclass")
    systemProperty("io.netty.noUnsafe", "true")
}

tasks.withType<JavaExec>().configureEach {
    javaLauncher.set(
        toolchains.launcherFor {
            languageVersion.set(JavaLanguageVersion.of(toolchainJavaVersion))
        }
    )
    jvmArgs("--enable-preview")
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    systemProperty("io.netty.noUnsafe", "true")
}

configurations {
    compileOnly {
        extendsFrom(configurations.annotationProcessor.get())
    }
}

repositories {
    mavenCentral()
}

extra["testcontainersVersion"] = "2.0.3"
extra["resilience4jVersion"] = "2.3.0"
// Fix CVE-2026-110879 beyond Spring Boot's managed Jackson 3 BOM.
extra["jackson-bom.version"] = "3.1.8"
// Fix CVE-2026-110879 in transitive Jackson 2 dependencies.
extra["jackson-2-bom.version"] = "2.22.4"
extra["httpclient5.version"] = "5.6.3"
extra["httpcore5.version"] = "5.4.3"

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-opentelemetry")
    implementation("org.springframework.boot:spring-boot-starter-cache")
    implementation("org.springframework.boot:spring-boot-starter-aspectj")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-webclient")
    implementation("org.springframework.boot:spring-boot-starter-websocket")

    runtimeOnly("io.micrometer:micrometer-registry-prometheus")
    runtimeOnly("io.netty:netty-resolver-dns-native-macos::osx-aarch_64")

    implementation("org.postgresql:postgresql")
    implementation("com.github.ben-manes.caffeine:caffeine")

    implementation("com.openai:openai-java:4.16.1")

    implementation("commons-io:commons-io:2.18.0")
    implementation("com.google.guava:guava:33.7.2-jre")
    implementation("software.amazon.awssdk:s3:2.29.35")
    implementation("me.paulschwarz:spring-dotenv:5.1.0")
    implementation("org.springframework.retry:spring-retry:2.0.13")

    implementation("io.github.resilience4j:resilience4j-spring-boot3:${property("resilience4jVersion")}")
    implementation("io.github.resilience4j:resilience4j-bulkhead:${property("resilience4jVersion")}")
    implementation("io.github.resilience4j:resilience4j-micrometer:${property("resilience4jVersion")}")
    implementation("io.github.resilience4j:resilience4j-reactor:${property("resilience4jVersion")}")

    implementation("com.google.errorprone:error_prone_annotations:2.36.0")
    implementation("org.jsoup:jsoup:1.23.2")
    implementation("com.vladsch.flexmark:flexmark:0.64.8")
    implementation("com.vladsch.flexmark:flexmark-ext-autolink:0.64.8")
    implementation("com.vladsch.flexmark:flexmark-ext-gfm-strikethrough:0.64.8")
    implementation("com.vladsch.flexmark:flexmark-ext-gfm-tasklist:0.64.8")
    implementation("com.vladsch.flexmark:flexmark-ext-tables:0.64.8")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-cache-test")
    testImplementation("org.springframework.boot:spring-boot-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-webflux-test")
    testImplementation("org.springframework.boot:spring-boot-jdbc-test")
    testImplementation("io.projectreactor:reactor-test")
    testImplementation("org.springframework.security:spring-security-test")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.testcontainers:testcontainers-localstack")
}

dependencyManagement {
    imports {
        mavenBom("org.testcontainers:testcontainers-bom:${property("testcontainersVersion")}")
    }
}

tasks.named<Test>("test") {
    useJUnitPlatform()
}

tasks.named<Jar>("jar") {
    enabled = false
}

val skipFrontend = project.hasProperty("skipFrontend")
val pnpmExecutable = if (System.getProperty("os.name").lowercase().contains("windows")) "pnpm.cmd" else "pnpm"

val frontendInstall = tasks.register<Exec>("frontendInstall") {
    workingDir = file("frontend")
    commandLine(pnpmExecutable, "install", "--frozen-lockfile")
    enabled = !skipFrontend
}

val frontendCheck = tasks.register<Exec>("frontendCheck") {
    workingDir = file("frontend")
    commandLine(pnpmExecutable, "run", "check")
    dependsOn(frontendInstall)
    enabled = !skipFrontend
}

val frontendTest = tasks.register<Exec>("frontendTest") {
    workingDir = file("frontend")
    commandLine(pnpmExecutable, "run", "test")
    dependsOn(frontendInstall)
    enabled = !skipFrontend
}

val frontendBuild = tasks.register<Exec>("frontendBuild") {
    workingDir = file("frontend")
    commandLine(pnpmExecutable, "run", "build")
    dependsOn(frontendInstall)
    enabled = !skipFrontend
}

val verifyNoFrontendFallbackHtml = tasks.register("verifyNoFrontendFallbackHtml") {
    if (!skipFrontend) {
        dependsOn(frontendBuild)
    }
    // Both sources processResources packages into static/frontend/.
    val forbiddenFallbackHtml = listOf(
        layout.projectDirectory.file("frontend/dist/index.html"),
        layout.projectDirectory.file("src/main/resources/static/frontend/index.html"),
    )
    doLast {
        forbiddenFallbackHtml.firstOrNull { it.asFile.exists() }?.let { found ->
            throw GradleException(
                "Forbidden fallback entrypoint detected at ${found.asFile.relativeTo(projectDir)}. " +
                    "Public HTML must be served by backend controllers only."
            )
        }
    }
}

// The Vite bundle (frontend/dist) and web icons (favicon, apple-touch-icon, manifest) ship into the
// Spring Boot static root of the build output, so no build writes into the source tree. Icons are served
// at root paths (e.g. /favicon.svg) regardless of -PskipFrontend; listed after src/main/resources so
// their copy wins over any stale bundle or icon an older build left under static/.
tasks.named<ProcessResources>("processResources") {
    dependsOn(verifyNoFrontendFallbackHtml)
    from("frontend/dist") {
        into("static/frontend")
        duplicatesStrategy = DuplicatesStrategy.INCLUDE
    }
    from("frontend/public") {
        include("favicon*")
        include("apple-touch-icon*")
        include("site.webmanifest")
        into("static")
        duplicatesStrategy = DuplicatesStrategy.INCLUDE
    }
}

tasks.named("check") {
    dependsOn(frontendCheck, frontendTest)
}

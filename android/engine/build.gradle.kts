import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
        allWarningsAsErrors.set(true)
    }
}

val boardsDir = rootDir.resolve("../boards").canonicalFile

dependencies {
    testImplementation(libs.junit)
}

tasks.test {
    systemProperty("tracelab.boards", boardsDir.path)
    systemProperty("tracelab.assets", rootDir.resolve("app/src/main/assets").path)
    maxHeapSize = "2g"
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
    }
}

val reportDir: String = providers.gradleProperty("tracelab.report").getOrElse(layout.buildDirectory.dir("tracelab-report").get().asFile.path)

tasks.register<JavaExec>("artifacts") {
    group = "tracelab"
    description = "Derives the cosmetic, repaired and negative-control boards and the thermal benchmark."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.tracelab.engine.pipeline.ArtifactsKt")
    args(boardsDir.path, reportDir)
    maxHeapSize = "2g"
}

tasks.register<JavaExec>("liveTrials") {
    group = "tracelab"
    description = "Runs the three live repair trials through the loopback relay and records them."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.tracelab.engine.ai.LiveTrialsKt")
    args(boardsDir.path, reportDir, providers.gradleProperty("tracelab.relay").getOrElse("http://127.0.0.1:8787"), rootDir.resolve("app/src/main/assets").path)
    maxHeapSize = "2g"
}

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
}

val boardsRoot = rootDir.resolve("../boards").canonicalFile
val boardAssets = layout.buildDirectory.dir("generated/boardAssets")

val copyBoardAssets = tasks.register<Sync>("copyBoardAssets") {
    from(boardsRoot) {
        include("*/upstream/LICENSE", "*/derived/cosmetic/*.kicad_pcb", "*/derived/cosmetic/*.kicad_pro")
        include { it.isDirectory || it.path.matches(Regex("[^/]+/upstream/[^/]+\\.kicad_(pcb|pro)")) && !boardsRoot.resolve(it.path.substringBefore('/') + "/derived/cosmetic").isDirectory }
    }
    includeEmptyDirs = false
    into(boardAssets.map { it.dir("board") })
}

android {
    namespace = "com.tracelab.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.tracelab.app"
        minSdk = 35
        targetSdk = 35
        versionCode = 2
        versionName = "1.0.1"

        ndk { abiFilters.add("arm64-v8a") }
    }

    sourceSets["main"].assets.srcDir(boardAssets)

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    packaging {
        jniLibs {
            keepDebugSymbols += "**/libandroidx.graphics.path.so"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
        allWarningsAsErrors.set(true)
    }
}

tasks.named("preBuild") { dependsOn(copyBoardAssets) }

dependencies {
    implementation(project(":engine"))
    implementation(libs.androidx.core.ktx)
    implementation(platform(libs.spatial.bom))
    implementation(libs.spatial.core)
    implementation(libs.spatial.ui.platform)
    implementation(libs.spatial.ui.foundation)
    implementation(libs.spatial.ui.design)
    implementation(libs.spatial.ui.sense)
    implementation(libs.spatial.ui.tracking)
    implementation(libs.androidx.ui.tooling)
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.appcompat)
    testImplementation(libs.junit)
    debugImplementation(libs.androidx.ui.tooling.preview)
}

configurations.all {
    resolutionStrategy {
        exclude("androidx.compose.ui", "ui")
        exclude("androidx.compose.ui", "ui-graphics")
        exclude("androidx.compose.ui", "ui-text")
        exclude("androidx.compose.foundation", "foundation")
    }
}

tasks.withType<Test>().configureEach {
    systemProperty("tracelab.boards", rootDir.resolve("../boards").canonicalPath)
    systemProperty("tracelab.assets", rootDir.resolve("app/src/main/assets").path)
    maxHeapSize = "2g"
}

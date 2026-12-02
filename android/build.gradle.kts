import java.util.Properties

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.kotlin.jvm) apply false
}

val localBuildRoot: String? = rootDir.resolve("local.properties")
    .takeIf { it.exists() }
    ?.let { file -> Properties().apply { file.inputStream().use(::load) }.getProperty("build.root") }

if (localBuildRoot != null) {
    allprojects {
        layout.buildDirectory.set(file("$localBuildRoot/${project.path.replace(':', '/')}"))
    }
}

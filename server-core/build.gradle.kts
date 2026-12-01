plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "nl.tippie.phpserver.core"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.datastore.preferences)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation("org.json:json:20250517")
}

// `-Pphpserver.renderDir=<dir>` makes ConfigTemplatesTest write all generated configs
// there, for validation with real server binaries (scripts/validate_configs.sh).
tasks.withType<Test>().configureEach {
    listOf("phpserver.renderDir", "phpserver.pmaDownloadTo", "phpserver.pmaZip", "phpserver.mariadbSocket", "phpserver.mariadbPassword").forEach { key ->
        (project.findProperty(key) as String?)?.let { systemProperty(key, it) }
    }
}

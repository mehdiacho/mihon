plugins {
    alias(mihonx.plugins.android.library)
    alias(mihonx.plugins.spotless)

    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "mihon.core.ebook"

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(projects.core.archive)
    implementation(projects.core.common)

    implementation(libs.jsoup)
    implementation(libs.xmlutil.core)
    implementation(libs.pdfbox.android)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.bundles.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

afterEvaluate {
    tasks.withType<Test>().configureEach {
        val cfgName = if (name.contains("Release", ignoreCase = true)) {
            "releaseUnitTestRuntimeClasspath"
        } else {
            "debugUnitTestRuntimeClasspath"
        }
        val cfg = configurations.findByName(cfgName) ?: return@configureEach
        classpath += cfg.incoming.artifactView {
            attributes {
                attribute(Attribute.of("artifactType", String::class.java), "android-assets")
            }
        }.files
    }
}

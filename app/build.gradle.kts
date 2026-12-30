import com.android.build.api.variant.ApplicationVariant
import com.android.build.api.variant.BuildConfigField
import com.google.firebase.crashlytics.buildtools.gradle.CrashlyticsExtension
import mihon.gradle.Config
import mihon.gradle.getCurrentTime
import mihon.gradle.getLatestCommitCount
import mihon.gradle.getLatestCommitSha
import mihon.gradle.getLatestCommitTime
import mihon.gradle.tasks.ReplaceShortcutsPlaceholderTask
import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(mihonx.plugins.android.application)
    alias(mihonx.plugins.compose)
    alias(mihonx.plugins.spotless)

    alias(libs.plugins.metro)
    alias(libs.plugins.aboutLibraries)
    alias(libs.plugins.androidx.baselineProfile)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.apollo)
}

if (Config.includeTelemetry) {
    pluginManager.apply {
        apply(libs.plugins.google.services.get().pluginId)
        apply(libs.plugins.firebase.crashlytics.get().pluginId)
    }
}

val keystorePropertiesFile = layout.settingsDirectory.file("keystore.properties").asFile

android {
    namespace = "eu.kanade.tachiyomi"

    defaultConfig {
        applicationId = "app.mihon"

        versionCode = 39
        versionName = "0.21.3"

        buildConfigField("boolean", "TELEMETRY_INCLUDED", "${Config.includeTelemetry}")
        buildConfigField("boolean", "UPDATER_ENABLED", "${Config.enableUpdater}")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    if (System.getenv("MIHON_GITHUB_RELEASE").toBoolean()) {
        signingConfigs {
            named("debug") {
                storeFile = file(System.getenv("storeFile"))
                storePassword = System.getenv("storePassword")
                keyAlias = System.getenv("keyAlias")
                keyPassword = System.getenv("keyPassword")
            }
        }
    } else if (keystorePropertiesFile.exists()) {
        val keystoreProperties = FileInputStream(keystorePropertiesFile).use { Properties().apply { load(it) } }

        signingConfigs {
            named("debug") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    // AGP only makes unit tests for this build type. CI runs testDebugUnitTest, so the
    // default stays debug; -PdevTests moves them to customDev for the local loop.
    if (project.hasProperty("devTests")) {
        testBuildType = "customDev"
    }

    buildTypes {
        val debug = getByName("debug") {
            applicationIdSuffix = ".dev"
            isPseudoLocalesEnabled = true

            manifestPlaceholders["tachimanaMigrateHost"] = "migrate-dev"
            manifestPlaceholders["tachimanaLinkHost"] = "link-dev"
            buildConfigField("String", "TACHIMANA_VARIANT_ID", "\"dev\"")
            buildConfigField("String", "TACHIMANA_MIGRATE_HOST", "\"migrate-dev\"")
            buildConfigField("String", "TACHIMANA_LINK_HOST", "\"link-dev\"")
        }
        val release = getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true

            signingConfig = debug.signingConfig

            isProfileable = true

            proguardFiles("proguard-android-optimize.txt", "proguard-rules.pro")

            manifestPlaceholders["tachimanaMigrateHost"] = "migrate"
            manifestPlaceholders["tachimanaLinkHost"] = "link-release"
            buildConfigField("String", "TACHIMANA_VARIANT_ID", "\"release\"")
            buildConfigField("String", "TACHIMANA_MIGRATE_HOST", "\"migrate\"")
            buildConfigField("String", "TACHIMANA_LINK_HOST", "\"link-release\"")
        }

        val commonMatchingFallbacks = listOf(release.name)

        create("foss") {
            initWith(release)

            applicationIdSuffix = ".foss"

            matchingFallbacks.addAll(commonMatchingFallbacks)

            manifestPlaceholders["tachimanaMigrateHost"] = "migrate-foss"
            manifestPlaceholders["tachimanaLinkHost"] = "link-foss"
            buildConfigField("String", "TACHIMANA_VARIANT_ID", "\"foss\"")
            buildConfigField("String", "TACHIMANA_MIGRATE_HOST", "\"migrate-foss\"")
            buildConfigField("String", "TACHIMANA_LINK_HOST", "\"link-foss\"")
        }
        create("nightly") {
            initWith(release)

            applicationIdSuffix = ".debug"

            matchingFallbacks.addAll(commonMatchingFallbacks)

            manifestPlaceholders["tachimanaMigrateHost"] = "migrate-debug"
            manifestPlaceholders["tachimanaLinkHost"] = "link-debug"
            buildConfigField("String", "TACHIMANA_VARIANT_ID", "\"debug\"")
            buildConfigField("String", "TACHIMANA_MIGRATE_HOST", "\"migrate-debug\"")
            buildConfigField("String", "TACHIMANA_LINK_HOST", "\"link-debug\"")
        }
        // Personal daily-driver build. Installs alongside upstream stable (app.mihon)
        // and preview (app.mihon.debug) instead of replacing either, and picks up the
        // amber launcher icon from src/custom/res. Signed with the local Android debug
        // key, which is fine because this applicationId has never been installed under
        // any other key -- see docs/fork.md.
        create("custom") {
            initWith(release)

            applicationIdSuffix = ".custom"
            versionNameSuffix = "-custom"

            matchingFallbacks.addAll(commonMatchingFallbacks)

            // Mihon's fork guidelines ask forks to change or disable the update
            // checker. It already defaults to off, but that is a -P property
            // anyone could pass by accident, and this build must never offer to
            // "update" itself to an upstream APK it is not signed with.
            buildConfigField("boolean", "UPDATER_ENABLED", "false")

            manifestPlaceholders["tachimanaMigrateHost"] = "migrate-custom"
            manifestPlaceholders["tachimanaLinkHost"] = "link-custom"
            buildConfigField("String", "TACHIMANA_VARIANT_ID", "\"custom\"")
            buildConfigField("String", "TACHIMANA_MIGRATE_HOST", "\"migrate-custom\"")
            buildConfigField("String", "TACHIMANA_LINK_HOST", "\"link-custom\"")
        }
        // custom without R8, for the edit-install loop on the phone. It has its own
        // applicationId: installed over custom, the unminified host made custom crash in
        // ART while loading its private extensions (SIGSEGV in LZ4_decompress_safe, on
        // every launch), so the two must never share an install. BUILD_TIME is the commit time, so BuildConfig doesn't change between edits and
        // force a wider recompile. With -PdevTests the unit tests run on it as well
        // (testCustomDevUnitTest), sharing the compile with the APK instead of compiling
        // the debug variant too. Build custom itself before committing, since R8 is what
        // breaks serialization.
        create("customDev") {
            initWith(getByName("custom"))

            isMinifyEnabled = false
            isShrinkResources = false

            applicationIdSuffix = ".customdev"
            versionNameSuffix = "-customdev"

            manifestPlaceholders["tachimanaMigrateHost"] = "migrate-customdev"
            manifestPlaceholders["tachimanaLinkHost"] = "link-customdev"
            buildConfigField("String", "TACHIMANA_VARIANT_ID", "\"customdev\"")
            buildConfigField("String", "TACHIMANA_MIGRATE_HOST", "\"migrate-customdev\"")
            buildConfigField("String", "TACHIMANA_LINK_HOST", "\"link-customdev\"")
        }
        // Same app as custom, with its own applicationId so it can hold a
        // different library. custom carries a small library kept for exercising
        // the remote storage feature; this one carries the real one restored
        // from the upstream preview build, which is why they cannot be the same
        // install.
        create("temp") {
            initWith(release)

            applicationIdSuffix = ".temp"
            versionNameSuffix = "-temp"

            matchingFallbacks.addAll(commonMatchingFallbacks)

            buildConfigField("boolean", "UPDATER_ENABLED", "false")

            manifestPlaceholders["tachimanaMigrateHost"] = "migrate-temp"
            manifestPlaceholders["tachimanaLinkHost"] = "link-temp"
            buildConfigField("String", "TACHIMANA_VARIANT_ID", "\"temp\"")
            buildConfigField("String", "TACHIMANA_MIGRATE_HOST", "\"migrate-temp\"")
            buildConfigField("String", "TACHIMANA_LINK_HOST", "\"link-temp\"")
        }
        create("benchmark") {
            initWith(release)

            versionNameSuffix = "-benchmark"
            applicationIdSuffix = ".benchmark"

            matchingFallbacks.addAll(commonMatchingFallbacks)

            manifestPlaceholders["tachimanaMigrateHost"] = "migrate-benchmark"
            manifestPlaceholders["tachimanaLinkHost"] = "link-benchmark"
            buildConfigField("String", "TACHIMANA_VARIANT_ID", "\"benchmark\"")
            buildConfigField("String", "TACHIMANA_MIGRATE_HOST", "\"migrate-benchmark\"")
            buildConfigField("String", "TACHIMANA_LINK_HOST", "\"link-benchmark\"")
        }

        if (Config.includeTelemetry) {
            configureEach {
                configure<CrashlyticsExtension> {
                    mappingFileUploadEnabled = Config.uploadCrashlyticsMapping
                }
            }
        }
    }

    sourceSets {
        getByName("nightly").res.directories.add("src/debug/res")
        getByName("benchmark").res.directories.add("src/debug/res")
    }

    splits {
        abi {
            // Upstream ships five APKs. Only arm64-v8a is ever installed on the one
            // device this fork targets, and building the rest (plus the universal APK,
            // which bundles every ABI) is most of the wall-clock cost of a build.
            // Pass -PallAbis to restore the full upstream matrix -- needed when
            // producing artifacts for an upstream PR, not for day-to-day builds.
            val allAbis = project.hasProperty("allAbis")
            isEnable = true
            isUniversalApk = allAbis
            reset()
            if (allAbis) {
                include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
            } else {
                include("arm64-v8a")
            }
        }
    }

    packaging {
        jniLibs {
            keepDebugSymbols += listOf(
                "libandroidx.graphics.path",
                "libarchive-jni",
                "libconscrypt_jni",
                "libimagedecoder",
                "libquickjs",
                "libsqlite3x",
            )
                .map { "**/$it.so" }
        }
        resources {
            excludes += setOf(
                "kotlin-tooling-metadata.json",
                "LICENSE.txt",
                "META-INF/**/*.properties",
                "META-INF/**/LICENSE.txt",
                "META-INF/*.properties",
                "META-INF/*.version",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/NOTICE",
                "META-INF/README.md",
            )
        }
    }

    dependenciesInfo {
        includeInApk = Config.includeDependencyInfo
        includeInBundle = Config.includeDependencyInfo
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
        aidl = true
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.animation.ExperimentalAnimationApi",
            "-opt-in=androidx.compose.animation.graphics.ExperimentalAnimationGraphicsApi",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
            "-opt-in=androidx.compose.ui.ExperimentalComposeUiApi",
            "-opt-in=coil3.annotation.ExperimentalCoilApi",
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            "-opt-in=kotlinx.coroutines.FlowPreview",
            "-opt-in=kotlinx.coroutines.InternalCoroutinesApi",
            "-opt-in=kotlinx.serialization.ExperimentalSerializationApi",
        )
    }
}

baselineProfile {
    baselineProfileOutputDir = "baselineProfiles"
    mergeIntoMain = true
}

configurations.configureEach {
    exclude(group = "org.bouncycastle", module = "bcprov-jdk15to18")
}

dependencies {
    baselineProfile(projects.baselineProfile)

    implementation(projects.i18n)
    implementation(projects.icons.customMaterialSymbols)
    implementation(projects.icons.materialSymbols)
    implementation(projects.icons.simpleIcons)
    implementation(projects.core.archive)
    implementation(projects.core.common)
    implementation(projects.core.ebook) {
        exclude(group = "org.bouncycastle", module = "bcprov-jdk15to18")
    }
    implementation(projects.core.metro)
    implementation(projects.coreMetadata)
    implementation(projects.sourceApi)
    implementation(projects.sourceLocal)
    implementation(projects.data)
    implementation(projects.domain)
    implementation(projects.presentationCore)
    implementation(projects.presentationWidget)
    implementation(projects.telemetry)

    // Compose
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.animationGraphics)
    debugImplementation(libs.androidx.compose.uiTooling)
    implementation(libs.androidx.compose.uiToolingPreview)
    implementation(libs.androidx.compose.uiUtil)
    implementation(libs.androidx.navigationEvent)

    implementation(libs.androidx.interpolator)

    implementation(libs.androidx.paging.runtime)
    implementation(libs.androidx.paging.compose)

    implementation(libs.kotlin.reflect)

    implementation(libs.bundles.kotlinx.coroutines)

    implementation(libs.kotlinx.datetime)

    // AndroidX libraries
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.appCompat)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.constraintLayout)
    implementation(libs.androidx.core)
    implementation(libs.androidx.coreSplashScreen)
    implementation(libs.androidx.recyclerView)
    implementation(libs.androidx.viewPager)
    implementation(libs.androidx.profileInstaller)

    implementation(libs.bundles.androidx.lifecycle)

    // Job scheduling
    implementation(libs.androidx.work)

    // RxJava
    implementation(libs.rxJava)

    // Networking
    implementation(libs.bundles.okhttp)
    implementation(libs.okio)
    implementation(libs.conscrypt) // TLS 1.3 support for Android < 10

    // Data serialization (JSON, protobuf, xml)
    implementation(libs.bundles.serialization)

    // HTML parser & PDF
    implementation(libs.jsoup)
    implementation(libs.pdfbox.android) {
        exclude(group = "org.bouncycastle", module = "bcprov-jdk15to18")
    }

    // Disk
    implementation(libs.unifile)
    implementation(libs.bouncycastle.bcprov)
    // Fork: scans a TachiMana link QR code; Play Services owns the camera, so no permission here
    implementation(libs.play.services.code.scanner)

    // Preferences
    implementation(libs.androidx.preference)

    // Dependency injection
    implementation(libs.injekt)
    implementation(libs.metro.runtime)
    implementation(libs.metrox.viewmodel)
    implementation(libs.metrox.viewmodel.compose)

    // Image loading
    implementation(libs.bundles.coil)
    implementation(libs.subsamplingScaleImageView) {
        exclude(module = "image-decoder")
    }
    implementation(libs.image.decoder)

    implementation(libs.webgpuviewer)

    // UI libraries
    implementation(libs.material)
    implementation(libs.photoView)
    implementation(libs.directionalViewPager) {
        exclude(group = "androidx.viewpager", module = "viewpager")
    }
    implementation(libs.composeRichEditor)
    implementation(libs.aboutLibraries.compose)
    implementation(libs.bundles.voyager)
    implementation(libs.composeMaterialMotion)
    implementation(libs.swipe)
    implementation(libs.composeWebview)
    implementation(libs.composeGrid)
    implementation(libs.reorderable)
    implementation(libs.bundles.markdown)
    implementation(libs.materialKolor)

    // Logging
    implementation(libs.logcat)

    // Shizuku
    implementation(libs.bundles.shizuku)

    // String similarity
    implementation(libs.stringSimilarity)

    // GraphQL generation
    implementation(libs.apollo)
    implementation(libs.apollo.adapters)

    // Tests
    testImplementation(libs.bundles.test)
    testRuntimeOnly(libs.junit.platform.launcher)

    // For detecting memory leaks; see https://square.github.io/leakcanary/
    // debugImplementation(libs.leakCanary.android)
    implementation(libs.leakCanary.plumber)

    testImplementation(libs.kotlinx.coroutines.test)
}

apollo {
    val schemaBasePath = "src/main/graphql/mihon/graphql"
    service("anilist") {
        packageName.set("mihon.graphql.anilist")
        val srcDir = "$schemaBasePath/anilist"
        srcDir(file(srcDir))

        introspection {
            endpointUrl.set("https://graphql.anilist.co")
            schemaFile.set(file("$srcDir/anilist.graphqls"))
        }

        // ISO 3166-1 alpha-2 country code
        mapScalarToKotlinString("CountryCode")
    }

    service("kitsu") {
        packageName.set("mihon.graphql.kitsu")
        val srcDir = "$schemaBasePath/kitsu"
        srcDir(file(srcDir))
        android.defaultConfig.versionCode

        introspection {
            // Kitsu doesn't like requests without a UA
            headers.put(
                "User-Agent",
                "Mihon v${android.defaultConfig.versionName} (${android.defaultConfig.applicationId})",
            )
            endpointUrl.set("https://kitsu.app/api/graphql")
            schemaFile.set(file("$srcDir/kitsu.graphqls"))
        }

        // A date, expressed as an ISO8601 string
        mapScalarToKotlinString("Date")
        // An ISO 8601-encoded datetime
        mapScalar("ISO8601DateTime", "kotlin.time.Instant", "com.apollographql.adapter.core.KotlinInstantAdapter")
        // A loose key-value map in GraphQL
        mapScalar(
            "Map",
            "kotlin.collections.Map<String, Any?>",
            "mihon.graphql.kitsu.adapter.KitsuMapAdapter",
        )
    }

    service("shikimori") {
        packageName.set("mihon.graphql.shikimori")
        val srcDir = "$schemaBasePath/shikimori"
        srcDir(file(srcDir))

        introspection {
            endpointUrl.set("https://shikimori.io/api/graphql")
            schemaFile.set(file("$srcDir/shikimori.graphqls"))
        }

        // An ISO 8601-encoded date
        mapScalarToKotlinString("ISO8601Date")
    }

    service("suwayomi") {
        packageName.set("mihon.graphql.suwayomi")
        val srcDir = "$schemaBasePath/suwayomi"
        srcDir(file(srcDir))

        introspection {
            endpointUrl.set("http://localhost:4567/api/graphql")
            schemaFile.set(file("$srcDir/suwayomi.graphqls"))
        }
    }
}

val latestCommitCount = getLatestCommitCount()
val latestCommitSha = getLatestCommitSha()
val latestCommitTime = getLatestCommitTime()
val currentTime = getCurrentTime()

fun ApplicationVariant.buildConfigField(type: String, name: String, value: Provider<String>) {
    buildConfigFields?.put(name, value.map { BuildConfigField(type, it, null) })
}

androidComponents {
    onVariants { variant ->
        val isUnstableBuild = variant.buildType == "debug" || variant.buildType == "nightly"
        // The fork's own build types carry the commit count in their version name too.
        // custom and temp stamp the build time; customDev stamps the commit time so
        // BuildConfig stays the same between edits.
        val isForkBuild = variant.buildType in setOf("custom", "customDev", "temp")
        val buildTime = if (isUnstableBuild || variant.buildType in setOf("custom", "temp")) {
            currentTime
        } else {
            latestCommitTime
        }

        variant.buildConfigField("String", "COMMIT_COUNT", latestCommitCount.map { "\"$it\"" })
        variant.buildConfigField("String", "COMMIT_SHA", latestCommitSha.map { "\"$it\"" })
        variant.buildConfigField("String", "BUILD_TIME", buildTime.map { "\"$it\"" })

        if (isUnstableBuild || isForkBuild) {
            variant.outputs.forEach { output ->
                val versionName = output.versionName.get()
                output.versionName.set(latestCommitCount.map { "$versionName-$it" })
            }
        }
    }

    onVariants { variant ->
        val resSource = variant.sources.res ?: return@onVariants

        val variantName = variant.name.replaceFirstChar { it.uppercase() }
        val replaceShortcutsPlaceholderTask = tasks.register<ReplaceShortcutsPlaceholderTask>(
            "replace${variantName}ShortcutPlaceholder",
        ) {
            applicationId.set(variant.applicationId)
            shortcutsFile.set(projectDir.resolve("src/main/shortcuts.xml"))
        }
        resSource.addGeneratedSourceDirectory(replaceShortcutsPlaceholderTask) { it.outputDir }
    }

    onVariants(selector().withFlavor("default" to "standard")) {
        // Only excluding in standard flavor because this breaks
        // Layout Inspector's Compose tree
        it.packaging.resources.excludes.add("META-INF/*.version")
    }
}

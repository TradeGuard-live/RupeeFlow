import java.util.Properties
import java.io.FileInputStream
import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.naman.rupeeflow"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.naman.rupeeflow"
        minSdk = 29
        targetSdk = 36
        versionCode = 4
        versionName = "1.3.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }

        // Public Firebase client configuration only. No service-account key is accepted.
        for (key in listOf("FIREBASE_API_KEY", "FIREBASE_APP_ID", "FIREBASE_PROJECT_ID", "GOOGLE_WEB_CLIENT_ID", "SHARED_LINK_HOST", "FIREBASE_EMULATOR_HOST")) {
            val value = (project.findProperty("RUPEEFLOW_$key") as? String) ?: ""
            require(value.matches(Regex("[A-Za-z0-9_:.\\-]*"))) { "Invalid Firebase build property: $key" }
            buildConfigField("String", key, "\"$value\"")
        }
        manifestPlaceholders["sharedLinkHost"] = (project.findProperty("RUPEEFLOW_SHARED_LINK_HOST") as? String)?.ifBlank { null } ?: "unconfigured.invalid"

        // Configure Room schema export directory
        ksp {
            arg("room.schemaLocation", "$projectDir/schemas")
        }

        // ✅ Configurable HTTPS host & base URL for shareable UPI payment links (replaces deprecated Dynamic Links)
        val paymentLinkBaseUrl = (project.findProperty("RUPEEFLOW_PAYMENT_LINK_BASE_URL") as? String)
            ?.trim()
            ?.trimEnd('/')
            ?.takeIf { it.startsWith("https://") }
            ?: "https://rupeeflow-pay.web.app/pay"
        val parsedHost = try {
            URI(paymentLinkBaseUrl).host ?: "rupeeflow-pay.web.app"
        } catch (_: Exception) {
            "rupeeflow-pay.web.app"
        }
        val parsedPathPrefix = try {
            URI(paymentLinkBaseUrl).path?.takeIf { it.isNotBlank() } ?: "/pay"
        } catch (_: Exception) {
            "/pay"
        }
        buildConfigField("String", "PAYMENT_LINK_BASE_URL", "\"$paymentLinkBaseUrl\"")
        manifestPlaceholders["paymentLinkHost"] = parsedHost
        manifestPlaceholders["paymentLinkPathPrefix"] = parsedPathPrefix
    }

    // Production release signing config with permanent release/upload keystore requirement (NO debug fallback)
    signingConfigs {
        create("release") {
            val localProperties = Properties().apply {
                val localPropsFile = rootProject.file("local.properties")
                if (localPropsFile.exists()) {
                    FileInputStream(localPropsFile).use { load(it) }
                }
            }

            val keystorePath = System.getenv("KEYSTORE_FILE")
                ?: (project.findProperty("KEYSTORE_FILE") as? String)
                ?: localProperties.getProperty("release.keystore")
            val storePass = System.getenv("KEYSTORE_PASSWORD")
                ?: (project.findProperty("KEYSTORE_PASSWORD") as? String)
                ?: localProperties.getProperty("release.keystore.password")
                ?: ""
            val alias = System.getenv("KEY_ALIAS")
                ?: (project.findProperty("KEY_ALIAS") as? String)
                ?: localProperties.getProperty("release.key.alias")
                ?: ""
            val keyPass = System.getenv("KEY_PASSWORD")
                ?: (project.findProperty("KEY_PASSWORD") as? String)
                ?: localProperties.getProperty("release.key.password")
                ?: ""

            if (!keystorePath.isNullOrBlank()) {
                val kf = file(keystorePath)
                if (kf.exists()) {
                    storeFile = kf
                    storePassword = storePass
                    keyAlias = alias
                    keyPassword = keyPass
                }
            }
            // Fallback to debug keystore is strictly removed.
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val releaseSigning = signingConfigs.getByName("release")
            if (releaseSigning.storeFile != null && releaseSigning.storeFile!!.exists()) {
                signingConfig = releaseSigning
            } else {
                signingConfig = null
            }
        }
        debug {
            applicationIdSuffix = ""
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs = listOf(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi"
        )
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/INDEX.LIST"
            )
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }

    lint {
        checkReleaseBuilds = true
        abortOnError = true
        warningsAsErrors = false
        checkDependencies = true
        ignoreTestSources = true
        htmlReport = true
        xmlReport = true
    }

    sourceSets {
        getByName("test").assets.srcDir("$projectDir/schemas")
    }
}

dependencies {
    constraints {
        implementation("com.google.protobuf:protobuf-javalite:3.25.5") {
            because("Fix GHSA-735f-pc8j-v9w8 in the Firebase transitive dependency graph")
        }
        implementation("com.google.guava:guava:33.7.2-android") {
            because("Fix GHSA-xxph-c9ww-hj94 in the resolved Gmail client dependency graph")
        }
        testImplementation("org.bouncycastle:bcprov-jdk18on:1.85") {
            because("Fix OSV-reported ASN.1, name-constraint and cryptographic issues in the test dependency graph")
        }
    }
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.3")

    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
    implementation("com.google.firebase:firebase-appcheck-playintegrity")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")

    // AndroidX Core & Lifecycle
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    // Compose
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.animation:animation")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Navigation
    implementation("androidx.navigation:navigation-compose:2.8.4")

    // Room Database
    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    // DataStore Preferences
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // Biometric Authentication
    implementation("androidx.biometric:biometric:1.2.0-alpha05")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // QR Code Generation & Scanning
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")

    implementation("com.google.android.gms:play-services-auth:21.2.0")
    implementation("com.google.api-client:google-api-client-android:2.7.0")
    implementation("com.google.apis:google-api-services-gmail:v1-rev20240520-2.0.0")
    implementation("com.google.http-client:google-http-client-gson:1.45.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    // Testing
    testImplementation("junit:junit:4.13.2")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("org.json:json:20260719")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("org.mockito:mockito-core:5.14.2")
    testImplementation("androidx.room:room-testing:$roomVersion")
    testImplementation("androidx.sqlite:sqlite-framework:2.4.0")
    testImplementation("androidx.arch.core:core-testing:2.2.0")
    testImplementation("org.robolectric:robolectric:4.14.1")

    // Android Instrumentation Testing
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.room:room-testing:$roomVersion")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// Scan the resolved graph, including transitives, rather than an empty source scan.
tasks.register("writeDependencyInventory") {
    doLast {
        val coordinates = listOf("releaseRuntimeClasspath", "debugUnitTestRuntimeClasspath")
            .flatMap { name ->
                configurations.getByName(name).incoming.resolutionResult.allComponents.mapNotNull { component ->
                    (component.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier)?.let {
                        "${it.group}:${it.module}:${it.version}"
                    }
                }
            }.distinct().sorted()
        check(coordinates.isNotEmpty()) { "Dependency inventory must not be empty" }
        val report = layout.buildDirectory.file("reports/security/maven-dependencies.txt").get().asFile
        report.parentFile.mkdirs()
        report.writeText(coordinates.joinToString("\n", postfix = "\n"))
    }
}

// Strictly fail production release tasks if permanent release signing keystore is missing
gradle.taskGraph.whenReady {
    val releaseTaskPatterns = listOf("assembleRelease", "bundleRelease")
    val hasReleaseTask = allTasks.any { task ->
        releaseTaskPatterns.any { pattern -> task.name == pattern }
    }
    if (hasReleaseTask) {
        val releaseConfig = android.signingConfigs.findByName("release")
        val storeFile = releaseConfig?.storeFile
        if (storeFile == null || !storeFile.exists()) {
            throw GradleException(
                "PRODUCTION RELEASE SIGNING BLOCKED: Permanent release/upload keystore is missing or not configured. " +
                "Production release builds (assembleRelease / bundleRelease) require a permanent release/upload keystore " +
                "and will never silently fall back to debug signing. " +
                "Please configure KEYSTORE_FILE, KEYSTORE_PASSWORD, KEY_ALIAS, and KEY_PASSWORD via environment variables, " +
                "GitHub Actions secrets, or local.properties."
            )
        }
    }
}

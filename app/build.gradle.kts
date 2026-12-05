import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.roborazzi)
}

// Assinatura de release: lida de keystore/keystore.properties (fora do git).
val signingProps = Properties().apply {
    val f = rootProject.file("keystore/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "app.emi"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "app.emi"
        minSdk = 33
        targetSdk = 36
        versionCode = 6
        versionName = "0.4.1"
        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_static",
                    "-DCMAKE_BUILD_TYPE=Release",
                )
            }
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (signingProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = rootProject.file("keystore").resolve(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    packaging {
        // O NPU do Tensor (dispatch LiteRT) e a extensão sqlite-vec precisam das .so extraídas em nativeLibraryDir.
        jniLibs.useLegacyPackaging = true
        resources.excludes += listOf(
            "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES",
            "META-INF/*.kotlin_module", "META-INF/versions/**", "META-INF/INDEX.LIST",
            "META-INF/mailcap*", "META-INF/javamail*",
        )
        resources.pickFirsts += listOf("META-INF/mailcap", "META-INF/javamail.default.providers", "META-INF/javamail.default.address.map", "META-INF/javamail.charset.map")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
                it.maxHeapSize = "3g"
                // Cada classe em uma JVM: a lib nativa do SQLite só pode ser carregada por um classloader
                // (sandboxes Robolectric diferentes por @Config).
                it.forkEvery = 1
            }
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
        disable += listOf("MissingTranslation", "GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        optIn.addAll(
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.foundation.layout.ExperimentalLayoutApi",
        )
    }
}

dependencies {
    implementation(project(":core"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.navigation.compose)
    implementation(libs.core.ktx)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.work.runtime.ktx)
    implementation(libs.datastore.preferences)
    implementation(libs.documentfile)
    implementation(libs.sqlite.bundled)

    implementation(libs.litertlm.android)
    implementation(libs.litert.npu.google.tensor)
    implementation(libs.mlkit.text)

    implementation(libs.okhttp)
    implementation(libs.onnxruntime.android)
    implementation(libs.exifinterface)
    implementation(libs.pdfbox.android)
    implementation(libs.coil.compose)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.rule)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.work.testing)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}

// SQLite nativo do host (Linux x64) para os testes Robolectric: a mesma lib do sqlite-bundled-jvm,
// carregada pela classe Android do driver via java.library.path (registro JNI idêntico).
val hostNatives: Configuration by configurations.creating { isTransitive = false }
dependencies { hostNatives("androidx.sqlite:sqlite-bundled-jvm:${libs.versions.sqlite.get()}") }
val hostNativeDir = layout.buildDirectory.dir("host-natives")
val extractHostSqlite by tasks.registering(Copy::class) {
    from({ hostNatives.map { zipTree(it) } }) {
        include("natives/linux_x64/*")
        eachFile { relativePath = RelativePath(true, name) }
    }
    includeEmptyDirs = false
    into(hostNativeDir)
}
tasks.withType<Test>().configureEach {
    dependsOn(extractHostSqlite)
    systemProperty("java.library.path", hostNativeDir.get().asFile.absolutePath)
}

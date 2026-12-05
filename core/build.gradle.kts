plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    api(project(":websearch"))
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    api(libs.sqlite)
    api(libs.android.mail)
    api(libs.android.activation)
    implementation(libs.jsoup)
    // ONNX Runtime: a API Java é a mesma no Android (onnxruntime-android, no app) e no desktop (testes).
    compileOnly(libs.onnxruntime.jvm)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.sqlite.bundled)
    testImplementation(libs.greenmail)
    testImplementation(libs.onnxruntime.jvm)
}

// Compila o sqlite-vec como extensão carregável para o host (Linux), só para os testes JVM.
val thirdParty = rootProject.layout.projectDirectory.dir("third_party")
val hostVecLib = layout.buildDirectory.file("native-host/libsqlite_vec.so")
val buildHostSqliteVec by tasks.registering(Exec::class) {
    inputs.dir(thirdParty.dir("sqlite-vec"))
    outputs.file(hostVecLib)
    doFirst { hostVecLib.get().asFile.parentFile.mkdirs() }
    commandLine(
        "gcc", "-O2", "-fPIC", "-shared",
        "-I", thirdParty.dir("sqlite").asFile.path,
        "-I", thirdParty.dir("sqlite-vec").asFile.path,
        thirdParty.file("sqlite-vec/sqlite-vec.c").asFile.path,
        "-o", hostVecLib.get().asFile.path, "-lm",
    )
}

tasks.test {
    dependsOn(buildHostSqliteVec)
    systemProperty("emi.sqliteVec", hostVecLib.get().asFile.absolutePath)
}

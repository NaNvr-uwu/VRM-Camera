plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

// The face model is the same file the web app uses, so both tests are comparable.
val copyFaceModel by tasks.registering(Copy::class) {
    from(rootProject.file("../face_landmarker.bin")) { rename { "face_landmarker.task" } }
    into(layout.projectDirectory.dir("src/main/assets"))
}
tasks.named("preBuild") { dependsOn(copyFaceModel) }

android {
    namespace = "app.vrmcamera"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.yipsnap"
        minSdk = 29; targetSdk = 36
        versionCode = 15; versionName = "0.15"
        ndk { abiFilters += (findProperty("abi") as String? ?: "arm64-v8a") }
    }
    // The build on GitHub hands over the key. Without it the app stays unsigned and cannot be installed.
    val signingFile = System.getenv("SIGNING_FILE")
    if (signingFile != null) signingConfigs.create("own") {
        storeFile = File(signingFile); storeType = "pkcs12"; keyAlias = System.getenv("SIGNING_ALIAS")
        storePassword = System.getenv("SIGNING_PASSWORD"); keyPassword = storePassword
    }
    buildTypes { release { isMinifyEnabled = false; signingConfig = signingConfigs.findByName("own") } }
    androidResources { noCompress += "task" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    lint { checkReleaseBuilds = false }
}
kotlin { jvmToolchain(17) }

dependencies {
    implementation("com.google.mediapipe:tasks-vision:1.3.0") // same version as the web app
    val camerax = "1.5.3"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.activity:activity:1.10.1")
}

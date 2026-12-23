plugins {
    id("com.android.application")
}

android {
    namespace = "com.lab.wirelessscanner"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.lab.wirelessscanner"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    val camera = "1.6.2"
    implementation("androidx.camera:camera-camera2:$camera")
    implementation("androidx.camera:camera-lifecycle:$camera")
    implementation("androidx.camera:camera-view:$camera")
    implementation("androidx.camera:camera-mlkit-vision:$camera")
    implementation("androidx.activity:activity:1.12.4")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
}

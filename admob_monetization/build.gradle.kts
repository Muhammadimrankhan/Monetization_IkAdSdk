import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.library")
//    id("org.jetbrains.kotlin.android")
    alias(libs.plugins.kotlin.compose)
    id("maven-publish")
}

android {
    namespace = "com.monetization.ikadplugin"
    // Compose 1.13 needs API 37.1+ (minor SDK level); targetSdk stays 37.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        minSdk = 24

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")

    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
    }
    buildFeatures {
        buildConfig =true
        compose = true
    }
    publishing {
        singleVariant("release")
    }
}
group = "com.github.Muhammadimrankhan"
version = "0.3.0_nextgen"


afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("release") {
                from(components["release"])
                groupId = "com.github.Muhammadimrankhan"
                artifactId = "Monetization_IkAdSdk"
                version = "0.3.0_nextgen"
            }
        }
    }
}
//native compose me native destroy krvaya claude sy in version 0.1.32
dependencies {
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("com.google.android.material:material:1.14.0")
    // GMA Next-Gen SDK (replaces play-services-ads).
    api("com.google.android.libraries.ads.mobile.sdk:ads-mobile-sdk:1.7.0")
    implementation("androidx.lifecycle:lifecycle-process:2.11.1")
    implementation("androidx.compose.runtime:runtime:1.13.0")
    implementation("androidx.compose.ui:ui:1.13.0")
    // Compose ad slots: viewModel() helpers and LocalLifecycleOwner (exposed to consumers).
    api("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("com.android.billingclient:billing-ktx:9.1.0")
    //Text and Size-ing Libs
    implementation("com.intuit.sdp:sdp-android:1.1.1")
    implementation("com.intuit.ssp:ssp-android:1.1.1")
//    implementation(libs.koin)
    implementation("com.google.android.ump:user-messaging-platform:4.0.0")
    // IAB Tech Lab GPP decoder: reads US state opt-outs written by UMP for mediation partners.
    implementation("com.iabgpp:iabgpp-encoder:4.0.0")

    // Import the BoM for the Firebase platform
    implementation(platform("com.google.firebase:firebase-bom:35.3.0"))

    // Add the dependency for the Analytics library
    // When using the BoM, you don't specify versions in Firebase library dependencies
    implementation("com.google.firebase:firebase-analytics")
    // Meta mediation. Adapters still pull the legacy SDK, so it is excluded here; the exclusion
    // is written into the published POM so consuming apps inherit it.
    implementation("com.google.ads.mediation:facebook:6.22.1.0") {
        exclude(group = "com.google.android.gms", module = "play-services-ads")
        exclude(group = "com.google.android.gms", module = "play-services-ads-lite")
    }
    // Further bidding networks (Next-Gen adapters). Mintegral and Pangle need the extra Maven
    // repositories declared in settings.gradle.kts, in the consuming app too.
    listOf(
        "com.google.ads.mediation:mintegral:17.2.21.0",
        "com.google.ads.mediation:vungle:7.8.0.0", // Liftoff Monetize
        "com.google.ads.mediation:pangle:8.4.0.5.0",
        "com.google.ads.mediation:inmobi:11.5.1.0",
        "com.google.ads.mediation:bigo:6.2.0.1"
    ).forEach { adapter ->
        implementation(adapter) {
            exclude(group = "com.google.android.gms", module = "play-services-ads")
            exclude(group = "com.google.android.gms", module = "play-services-ads-lite")
        }
    }

}

// The legacy GMA SDK must never be on the classpath next to the Next-Gen SDK (duplicate classes).
configurations.configureEach {
    exclude(group = "com.google.android.gms", module = "play-services-ads")
    exclude(group = "com.google.android.gms", module = "play-services-ads-lite")
}

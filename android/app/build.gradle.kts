plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.weiai.suiji"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.weiai.suiji"
        minSdk = 26
        targetSdk = 36
        versionCode = 165
        versionName = "0.9.141"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.02.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.11.0")
    // FileProvider 用它（打开下载好的附件）；不是 compose 传递依赖的稳定来源
    implementation("androidx.core:core-ktx:1.17.0")

    // 不用 MSAL：其 common 依赖 com.microsoft.device.display:display-mask:0.3.0（公开仓库不存在）
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    // 拖拽排序标准库（Apache-2.0）：LazyGrid + animateItem，长按拖动/自动滚动由库处理
    // 跨列表拖拽：DragAndDropContainer + draggable/dropTarget/reorderableItem
    implementation(files("libs/compose-dnd-android-1.0.0-alpha01.aar"))
    // 卡片长按排序：专门处理 LazyColumn 拖动、让位和贴边自动滚（Apache-2.0）
    implementation(files("libs/reorderable-android-3.1.0.aar"))
}










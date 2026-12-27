import java.util.Properties
import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use(::load)
    }
}
val sdkDirPath: String = localProperties.getProperty("sdk.dir")
    ?: System.getenv("ANDROID_HOME")
    ?: System.getenv("ANDROID_SDK_ROOT")
    ?: ""
val hasSdkNdk = sdkDirPath.isNotBlank() &&
    file("$sdkDirPath/ndk").isDirectory &&
    (file("$sdkDirPath/ndk").listFiles()?.any { it.isDirectory } == true)

android {
    namespace = "com.arnab.stackcam"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.arnab.stackcam"
        minSdk = 29
        targetSdk = 35
        versionCode = 24
        versionName = "01.00.17"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        if (hasSdkNdk) {
            externalNativeBuild {
                cmake {
                    cppFlags += listOf("-std=c++17", "-O2", "-Wall")
                    arguments += listOf("-DANDROID_STL=c++_shared")
                }
            }
        }
    }

    signingConfigs {
        create("release") {
            val keystoreFile = System.getenv("KEYSTORE_FILE")
            if (!keystoreFile.isNullOrBlank() && file(keystoreFile).exists()) {
                storeFile = file(keystoreFile)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            val keystoreFile = System.getenv("KEYSTORE_FILE")
            signingConfig = if (!keystoreFile.isNullOrBlank() && file(keystoreFile).exists()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    buildFeatures {
        compose = true
        prefab = true
        buildConfig = true
    }

    if (hasSdkNdk) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.22.1"
            }
        }
    } else {
        sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("generated/jniLibs"))
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            pickFirsts += listOf("**/libc++_shared.so", "**/libopencv_java4.so")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

if (!hasSdkNdk) {
    val opencvPrefabDir = layout.buildDirectory.dir("native-opencv/prefab")
    val cmakeBuildDir = layout.buildDirectory.dir("native-cmake/arm64-v8a")
    val jniLibsOutDir = layout.buildDirectory.dir("generated/jniLibs/arm64-v8a")

    val opencvAarConfig = configurations.create("opencvAarExtract") {
        isTransitive = false
    }

    dependencies {
        add(opencvAarConfig.name, "org.opencv:opencv:4.13.0@aar")
    }

    val extractOpenCv = tasks.register("extractOpenCvPrefabArm64") {
        inputs.files(opencvAarConfig)
        outputs.dir(opencvPrefabDir)
        doLast {
            val aarFile = opencvAarConfig.singleFile
            val outRoot = opencvPrefabDir.get().asFile
            val includePrefix = "prefab/modules/opencv_java4/include/"
            val soEntry = "prefab/modules/opencv_java4/libs/android.arm64-v8a/libopencv_java4.so"
            val soOut = outRoot.resolve("lib/libopencv_java4.so")
            soOut.parentFile.mkdirs()

            ZipFile(aarFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    when {
                        entry.name.startsWith(includePrefix) && !entry.isDirectory -> {
                            val rel = entry.name.removePrefix(includePrefix)
                            val target = outRoot.resolve("include/$rel")
                            target.parentFile.mkdirs()
                            zip.getInputStream(entry).use { input ->
                                target.outputStream().use { output -> input.copyTo(output) }
                            }
                        }
                        entry.name == soEntry -> {
                            zip.getInputStream(entry).use { input ->
                                soOut.outputStream().use { output -> input.copyTo(output) }
                            }
                        }
                    }
                }
            }
        }
    }

    val configureNative = tasks.register<Exec>("configureNativeStackingEngineArm64") {
        dependsOn(extractOpenCv)
        val srcDir = file("src/main/cpp")
        inputs.file(srcDir.resolve("CMakeLists.txt"))
        outputs.dir(cmakeBuildDir)
        doFirst {
            cmakeBuildDir.get().asFile.mkdirs()
        }
        val includePath = opencvPrefabDir.get().asFile.resolve("include").absolutePath
        val libPath = opencvPrefabDir.get().asFile.resolve("lib/libopencv_java4.so").absolutePath
        commandLine(
            "cmake",
            "-S", srcDir.absolutePath,
            "-B", cmakeBuildDir.get().asFile.absolutePath,
            "-G", "Ninja",
            "-DCMAKE_BUILD_TYPE=Release",
            "-DCMAKE_CXX_COMPILER=clang++",
            "-DANDROID=ON",
            "-DOPENCV_PREFAB_INCLUDE=$includePath",
            "-DOPENCV_PREFAB_LIB=$libPath"
        )
    }

    val buildNative = tasks.register<Exec>("buildNativeStackingEngineArm64") {
        dependsOn(configureNative)
        inputs.dir(file("src/main/cpp"))
        outputs.file(jniLibsOutDir.map { it.file("libstacking_engine.so") })
        commandLine("cmake", "--build", cmakeBuildDir.get().asFile.absolutePath)
        doLast {
            val outDir = jniLibsOutDir.get().asFile
            outDir.mkdirs()
            val builtSo = cmakeBuildDir.get().asFile.resolve("libstacking_engine.so")
            builtSo.copyTo(outDir.resolve("libstacking_engine.so"), overwrite = true)
        }
    }

    tasks.named("preBuild") {
        dependsOn(buildNative)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    implementation(platform("androidx.compose:compose-bom:2024.11.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // OpenCV 4.13.0 Android SDK (Maven Central, includes Prefab module OpenCV::opencv_java4)
    implementation("org.opencv:opencv:4.13.0")

    // LiteRT in Google Play services (CompiledModel API, GPU + CPU fallback; no legacy GPU delegate / NNAPI)
    implementation("com.google.android.gms:play-services-litert:17.0.0")

    // Hardware HEIF (.heic) encoding
    implementation("androidx.heifwriter:heifwriter:1.2.0-alpha01")

    // 100% bundled offline ML Kit models for Refocus Editor "Auto" subject depth-bracket ONLY
    implementation("com.google.mlkit:segmentation-selfie:16.0.0-beta6")
    implementation("com.google.mlkit:object-detection:17.0.2")

    debugImplementation("androidx.compose.ui:ui-tooling")
}

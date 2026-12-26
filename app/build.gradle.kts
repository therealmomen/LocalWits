import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt.android)
}

android {
    namespace = "com.localmind.app"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    ndkVersion = "30.0.16248370" // strips the native libraries

    defaultConfig {
        applicationId = "com.localmind.app"
        minSdk = 31
        targetSdk = 37
        versionCode = 22
        versionName = "0.16.1"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        val store = System.getenv("SIGNING_STORE_FILE")
        if (!store.isNullOrEmpty()) {
            create("release") {
                storeFile = file(store)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            ndk {
                abiFilters += "x86_64" // the emulator
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without a key, the APK is built unsigned.
            signingConfig = signingConfigs.findByName("release")
        }
        // The release with the test of the agents inside, see AgentTest. It is never published.
        create("agentTest") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
        }
    }

    sourceSets {
        // The tasks and how they are judged, which the unit tests check too.
        getByName("agentTest").kotlin.directories += "src/agentTasks/kotlin"
        getByName("test").kotlin.directories += "src/agentTasks/kotlin"
    }

    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true // the service that Shizuku starts
    }

    packaging {
        // llama.cpp looks for its CPU libraries in a folder, so they have to be unpacked.
        jniLibs.useLegacyPackaging = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

/** The license page of the app shows these: our own notices, and those inside of Google's libraries. */
abstract class CopyLicenses : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val texts: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val libraries: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val folder: DirectoryProperty

    @TaskAction
    fun copy() {
        val target = folder.get().dir("licenses").asFile
        target.deleteRecursively()
        target.mkdirs()
        texts.forEach { it.copyTo(File(target, it.nameWithoutExtension + ".txt")) }
        for (library in libraries) ZipFile(library).use { zip ->
            val notices = listOf("LICENSE", "THIRD_PARTY_NOTICE.txt").mapNotNull(zip::getEntry)
            if (notices.isEmpty()) return@use
            File(target, library.nameWithoutExtension + ".txt").writeText(notices.joinToString("\n\n") { entry -> zip.getInputStream(entry).bufferedReader().readText() })
        }
    }
}

androidComponents.onVariants { variant ->
    val licenses = tasks.register<CopyLicenses>("copy${variant.name.replaceFirstChar(Char::uppercase)}Licenses") {
        texts.from(rootProject.files("LICENSE", "THIRD_PARTY_NOTICES.txt"))
        libraries.from(
            variant.runtimeConfiguration.incoming.artifactView {
                attributes.attribute(Attribute.of("artifactType", String::class.java), "aar")
                componentFilter { it is ModuleComponentIdentifier && it.group.startsWith("com.google.ai.edge") }
            }.files,
        )
    }
    variant.sources.assets?.addGeneratedSourceDirectory(licenses, CopyLicenses::folder)
}

// The tests use texts of the app.
android.testOptions.unitTests.isIncludeAndroidResources = true

dependencies {
    implementation(project(":data"))
    implementation(project(":engine-api"))
    implementation(project(":engine-llamacpp"))
    implementation(project(":engine-litert"))
    implementation(project(":mcp"))
    implementation(project(":skills"))
    implementation(project(":vector-search"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.work.runtime)
    implementation(libs.tesseract.android)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.viewmodel.compose)
    implementation(libs.kotlinx.serialization.json)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.navigation.suite)
    implementation(libs.androidx.compose.adaptive.layout)
    implementation(libs.androidx.compose.adaptive.navigation)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.markdown.renderer.m3)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    // Hilt 2.61 brings a reader that only understands Kotlin up to 2.4.
    ksp(libs.kotlin.metadata.jvm)

    testImplementation(libs.junit)
    testImplementation(libs.androidx.test.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.datastore.preferences)
    testImplementation(libs.androidx.room.runtime)
}

import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import com.android.build.api.instrumentation.InstrumentationScope
import java.util.Properties
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.SimpleRemapper

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

val signingPropsFile =
    System.getenv("PUREVIDEO_SIGNING_PROPS")?.takeIf { it.isNotBlank() }?.let(::file)
        ?: localProps.getProperty("signing.properties")?.takeIf { it.isNotBlank() }?.let(::file)
        ?: file("${System.getProperty("user.home")}/.pico-signing/signing.properties")

val releaseSigningProps = Properties().apply {
    if (signingPropsFile.isFile) signingPropsFile.inputStream().use { load(it) }
}

val previewSigningPropsFile =
    System.getenv("PUREVIDEO_PREVIEW_SIGNING_PROPS")?.takeIf { it.isNotBlank() }?.let(::file)
        ?: localProps.getProperty("preview.signing.properties")?.takeIf { it.isNotBlank() }?.let(::file)
        ?: file("${System.getProperty("user.home")}/.pico-signing/preview-signing.properties")

val previewSigningProps = Properties().apply {
    if (previewSigningPropsFile.isFile) previewSigningPropsFile.inputStream().use { load(it) }
}

val explicitSelfUpdateProp =
    (project.findProperty("purevideo.selfUpdate") as? String)?.toBooleanStrictOrNull()
val enableInAppUpdater =
    explicitSelfUpdateProp ?: releaseSigningProps.containsKey("storeFile")
val enableDebugInAppUpdater = explicitSelfUpdateProp == true
val explicitNdkVersion =
    (project.findProperty("purevideo.ndkVersion") as? String)?.takeIf { it.isNotBlank() }
val explicitCmakeVersion =
    (project.findProperty("purevideo.cmakeVersion") as? String)?.takeIf { it.isNotBlank() }

android {
    namespace = "dev.njzy.purevideo"
    compileSdk = 35
    if (explicitNdkVersion != null) {
        ndkVersion = explicitNdkVersion
    }
    // Instrumented tests compile and run against the signed R8 release app so device verification
    // exercises the exact production code path and bundled Mono2Stereo native pipeline.
    testBuildType = "release"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = explicitCmakeVersion ?: "3.22.1"
        }
    }

    defaultConfig {
        applicationId = "dev.njzy.purevideo"
        minSdk = 35
        targetSdk = 35
        versionCode = 155
        versionName = "1.0.55"

        buildConfigField("boolean", "IN_APP_UPDATE_ENABLED", "false")

        testInstrumentationRunner = "dev.njzy.purevideo.DiscTestRunner"
        // Share the release keep rules with the instrumentation APK so reflection-free test calls
        // still resolve the same unobfuscated entry points in both APKs.
        testProguardFiles("proguard-rules.pro")
        ndk { abiFilters.add("arm64-v8a") }
        externalNativeBuild {
            cmake {
                arguments("-DANDROID_STL=c++_static")
            }
        }
    }

    signingConfigs {
        if (releaseSigningProps.containsKey("storeFile")) {
            create("release") {
                storeFile = file(releaseSigningProps.getProperty("storeFile"))
                storePassword = releaseSigningProps.getProperty("storePassword")
                keyAlias = releaseSigningProps.getProperty("keyAlias")
                keyPassword = releaseSigningProps.getProperty("keyPassword")
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
        if (previewSigningProps.containsKey("storeFile")) {
            create("preview") {
                storeFile = file(previewSigningProps.getProperty("storeFile"))
                storePassword = previewSigningProps.getProperty("storePassword")
                keyAlias = previewSigningProps.getProperty("keyAlias")
                keyPassword = previewSigningProps.getProperty("keyPassword")
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    packaging {
        jniLibs {
            keepDebugSymbols += "**/*.so"
            // Unify libedge264mvc.so to the 16 KiB-aligned version shipped by PureMvc.aar
            pickFirsts += "lib/arm64-v8a/libedge264mvc.so"
            // Keep only the B3110 AArch64 QNN HTP V81 runtime shipped with the native Mono2Stereo pipeline;
            // prune unused QNN architectures, the online HTP compiler, GPU backend and DSP Skel.
            excludes += listOf(
                "**/libQnnDsp*.so",
                "**/libQnnGpu.so",
                "**/libQnnHtpPrepare.so",
                "**/libQnnHtpV68*.so",
                "**/libQnnHtpV69*.so",
                "**/libQnnHtpV73*.so",
                "**/libQnnHtpV75*.so",
                "**/libQnnHtpV79*.so",
                "**/libQnnHtpV81Skel.so",
            )
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            if (enableDebugInAppUpdater) {
                buildConfigField("boolean", "IN_APP_UPDATE_ENABLED", "true")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = false
            if (enableInAppUpdater) {
                buildConfigField("boolean", "IN_APP_UPDATE_ENABLED", "true")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
            signingConfig = signingConfigs.findByName("preview") ?: signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            buildConfigField("boolean", "IN_APP_UPDATE_ENABLED", "false")
        }
    }
    sourceSets {
        if (enableInAppUpdater) {
            getByName("release").manifest.srcFile("src/selfUpdate/AndroidManifest.xml")
        }
        if (enableDebugInAppUpdater) {
            getByName("debug").manifest.srcFile("src/selfUpdate/AndroidManifest.xml")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
        freeCompilerArgs += listOf("-Xbackend-threads=0")
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

// dcerpc uses the desktop RMI exception only to report decoding failures. Android
// has no java.rmi package. Keep both constructor signatures in our IOException.
abstract class AndroidDcerpcExceptions : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun isInstrumentable(classData: ClassData) =
        classData.className.startsWith("com.rapid7.client.dcerpc.")

    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor =
        ClassRemapper(nextClassVisitor, SimpleRemapper(
            "java/rmi/UnmarshalException", "dev/njzy/purevideo/core/source/SmbRpcDecodeException"
        ))
}

androidComponents.onVariants { variant ->
    variant.instrumentation.transformClassesWith(AndroidDcerpcExceptions::class.java, InstrumentationScope.ALL) {}
}

dependencies {
    // PureMvc.aar listed first so its 16 KiB-aligned libedge264mvc.so is always authoritative
    implementation(files("libs/PureMvc.aar"))
    implementation(fileTree("libs") {
        include("*.jar", "*.aar")
        exclude("PureMvc.aar")
    })
    testImplementation(files("test-libs/json.jar"))
    implementation(libs.probe.viewmodel)
    implementation(libs.probe.activity)
    implementation(libs.androidx.core.ktx)
    implementation(platform(libs.spatial.bom))
    implementation(libs.spatial.core)
    implementation(libs.spatial.ui.platform)
    implementation(libs.spatial.ui.foundation)
    implementation(libs.spatial.ui.design)
    implementation(libs.spatial.ui.sense)
    implementation(libs.spatial.ui.tracking)
    implementation(libs.androidx.ui.tooling)
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.appcompat)
    implementation("com.hierynomus:smbj:0.14.0")
    implementation("com.rapid7.client:dcerpc:0.12.13") {
        exclude(group = "com.hierynomus", module = "smbj")
        // Reuse the Android Guava jar already shipped in app/libs.
        exclude(group = "com.google.guava", module = "guava")
    }
    testImplementation(libs.junit)
    debugImplementation(libs.androidx.ui.tooling.preview)
}

configurations.all {
    exclude(group = "androidx.compose.material", module = "material-icons-core")
    exclude(group = "com.google.guava", module = "listenablefuture")
    resolutionStrategy {
        exclude("androidx.compose.ui", "ui")
        exclude("androidx.compose.ui", "ui-graphics")
        exclude("androidx.compose.ui", "ui-text")
        exclude("androidx.compose.foundation", "foundation")
    }
}

import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import com.android.build.api.instrumentation.InstrumentationScope
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipInputStream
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

val quickjsVersion = "v0.19.0"
val quickjsAmalgamUrl =
    "https://github.com/quickjs-ng/quickjs/releases/download/$quickjsVersion/quickjs-amalgam.zip"
val quickjsAmalgamSha256 =
    "755a7a2f1c432402e31d7b7e903be09ce30d73a3be6ed4c9f219e1c0621946c7"
val quickjsGeneratedDir = layout.buildDirectory.dir("generated/quickjs-ng/$quickjsVersion")
val quickjsArchiveOverride =
    System.getenv("PUREVIDEO_QUICKJS_ARCHIVE")?.takeIf { it.isNotBlank() }
        ?: (project.findProperty("purevideo.quickjsArchive") as? String)?.takeIf { it.isNotBlank() }

fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            digest.update(buf, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

val prepareQuickJsSource by tasks.registering {
    group = "build setup"
    description = "Downloads (if not cached), verifies SHA-256, and extracts QuickJS-ng $quickjsVersion amalgamation sources."
    inputs.property("quickjsVersion", quickjsVersion)
    inputs.property("quickjsAmalgamUrl", quickjsAmalgamUrl)
    inputs.property("quickjsAmalgamSha256", quickjsAmalgamSha256)
    outputs.dir(quickjsGeneratedDir)

    val cacheDir = File(gradle.gradleUserHomeDir, "caches/purevideo-native")
    val cachedZip = File(cacheDir, "quickjs-ng-$quickjsVersion-amalgam.zip")
    val isOfflineBuild = gradle.startParameter.isOffline
    val archiveOverridePath = quickjsArchiveOverride
    val outDirProvider = quickjsGeneratedDir

    doLast {
        val archiveFile =
            if (archiveOverridePath != null) {
                File(archiveOverridePath).also {
                    if (!it.isFile) {
                        throw GradleException("PUREVIDEO_QUICKJS_ARCHIVE not found: ${it.absolutePath}")
                    }
                    val actual = sha256Hex(it)
                    if (!actual.equals(quickjsAmalgamSha256, ignoreCase = true)) {
                        throw GradleException(
                            "QuickJS-ng archive SHA-256 mismatch for ${it.absolutePath}: expected $quickjsAmalgamSha256, got $actual"
                        )
                    }
                }
            } else {
                val cacheValid =
                    cachedZip.isFile && sha256Hex(cachedZip).equals(quickjsAmalgamSha256, ignoreCase = true)
                if (!cacheValid) {
                    if (isOfflineBuild) {
                        throw GradleException(
                            "QuickJS-ng $quickjsVersion archive is not cached at ${cachedZip.absolutePath}. " +
                                "Run once without --offline to populate cache, or pass -Ppurevideo.quickjsArchive=/path/to/quickjs-amalgam.zip."
                        )
                    }
                    cacheDir.mkdirs()
                    val tmpZip = File(cacheDir, "${cachedZip.name}.${System.nanoTime()}.tmp")
                    try {
                        var currentUrl = quickjsAmalgamUrl
                        var redirects = 0
                        while (true) {
                            val conn = (URI(currentUrl).toURL().openConnection() as HttpURLConnection).apply {
                                instanceFollowRedirects = false
                                connectTimeout = 15_000
                                readTimeout = 30_000
                                setRequestProperty("User-Agent", "PureVideo-Gradle-Build")
                            }
                            try {
                                val code = conn.responseCode
                                if (code in listOf(301, 302, 303, 307, 308)) {
                                    val loc = conn.getHeaderField("Location")
                                        ?: throw GradleException("Redirect without Location header for $currentUrl")
                                    if (++redirects > 6) throw GradleException("Too many redirects downloading $quickjsAmalgamUrl")
                                    currentUrl = URI(currentUrl).resolve(loc).toString()
                                    continue
                                }
                                if (code !in 200..299) {
                                    throw GradleException("Failed to download $quickjsAmalgamUrl (HTTP $code)")
                                }
                                conn.inputStream.use { input ->
                                    tmpZip.outputStream().use { output -> input.copyTo(output) }
                                }
                                break
                            } finally {
                                conn.disconnect()
                            }
                        }
                        val actual = sha256Hex(tmpZip)
                        if (!actual.equals(quickjsAmalgamSha256, ignoreCase = true)) {
                            throw GradleException(
                                "Downloaded QuickJS-ng $quickjsVersion SHA-256 mismatch: expected $quickjsAmalgamSha256, got $actual"
                            )
                        }
                        Files.move(
                            tmpZip.toPath(),
                            cachedZip.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                        )
                    } finally {
                        if (tmpZip.exists()) tmpZip.delete()
                    }
                }
                cachedZip
            }

        val outDir = outDirProvider.get().asFile
        outDir.mkdirs()
        val requiredFiles = setOf("quickjs-amalgam.c", "quickjs.h")
        val marker = File(outDir, ".sha256")
        val alreadyExtracted =
            marker.isFile &&
                marker.readText().trim().equals(quickjsAmalgamSha256, ignoreCase = true) &&
                requiredFiles.all { File(outDir, it).isFile }
        if (!alreadyExtracted) {
            val extracted = mutableSetOf<String>()
            ZipInputStream(archiveFile.inputStream().buffered()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val name = entry.name.substringAfterLast('/')
                    if (!entry.isDirectory && name in requiredFiles) {
                        val dest = File(outDir, name)
                        dest.outputStream().use { zis.copyTo(it) }
                        extracted.add(name)
                    }
                    zis.closeEntry()
                }
            }
            if (extracted != requiredFiles) {
                throw GradleException("QuickJS-ng archive missing required files: ${requiredFiles - extracted}")
            }
            marker.writeText("$quickjsAmalgamSha256\n")
        }
    }
}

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
        versionCode = 158
        versionName = "1.0.58"

        buildConfigField("boolean", "IN_APP_UPDATE_ENABLED", "false")

        testInstrumentationRunner = "dev.njzy.purevideo.DiscTestRunner"
        // Share the release keep rules with the instrumentation APK so reflection-free test calls
        // still resolve the same unobfuscated entry points in both APKs.
        testProguardFiles("proguard-rules.pro")
        ndk { abiFilters.add("arm64-v8a") }
        externalNativeBuild {
            cmake {
                arguments(
                    "-DANDROID_STL=c++_static",
                    "-DPUREVIDEO_QUICKJS_DIR=${quickjsGeneratedDir.get().asFile.absolutePath}",
                )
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

    androidResources {
        noCompress += listOf("glb", "usdz")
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

tasks.matching { it.name.startsWith("configureCMake") || it.name.startsWith("buildCMake") }.configureEach {
    dependsOn(prepareQuickJsSource)
}

tasks.withType<Test>().configureEach {
    dependsOn(prepareQuickJsSource)
    systemProperty("purevideo.quickjs.dir", quickjsGeneratedDir.get().asFile.absolutePath)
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

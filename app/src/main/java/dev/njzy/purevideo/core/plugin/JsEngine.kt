package dev.njzy.purevideo.core.plugin

import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class QuickJsException @JvmOverloads constructor(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

interface HostBridgeCallback {
    fun onHostCall(op: String, payloadJson: String): String

    /** Called from native JNI (`pure_js_jni.c`) using standard UTF-8 byte arrays (emoji-safe). */
    fun onHostCallBytes(opBytes: ByteArray, payloadBytes: ByteArray): ByteArray {
        val op = opBytes.toString(Charsets.UTF_8)
        val payload = payloadBytes.toString(Charsets.UTF_8)
        return onHostCall(op, payload).toByteArray(Charsets.UTF_8)
    }
}

interface JsEngine : AutoCloseable {
    fun eval(script: String, filename: String = "<eval>", timeoutMs: Long = 15_000L): String
}

/**
 * JNI bridge into QuickJS-ng (`libpurejs.so` on Android arm64-v8a; auto-compiled host shared
 * library from the Gradle-cached QuickJS-ng amalgamation during JVM unit tests).
 */
object QuickJsNativeBridge {
    @Volatile private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val vmName = System.getProperty("java.vm.name").orEmpty()
            val runtimeName = System.getProperty("java.runtime.name").orEmpty()
            val isAndroid =
                vmName.contains("Dalvik", ignoreCase = true) ||
                    runtimeName.contains("Android", ignoreCase = true)
            if (isAndroid) {
                System.loadLibrary("purejs")
            } else {
                val hostLib = ensureHostLibraryCompiled()
                System.load(hostLib.absolutePath)
            }
            loaded = true
        }
    }

    private fun ensureHostLibraryCompiled(): File {
        val cppDir = locateCppDir()
        val osName = System.getProperty("os.name").orEmpty().lowercase()
        val isMac = osName.contains("mac") || osName.contains("darwin")
        val ext = if (isMac) "dylib" else "so"
        val appDir = cppDir.parentFile?.parentFile?.parentFile ?: cppDir
        val quickjsDir = locateQuickJsDir(appDir)
        val outDir = File(appDir, "build/tmp/quickjs-host")
        outDir.mkdirs()
        val outLib = File(outDir, "libpurejs_host.$ext")

        val sources =
            listOf(
                File(cppDir, "pure_js_jni.c"),
                File(quickjsDir, "quickjs-amalgam.c"),
            )
        val newestSrc =
            (sources + File(quickjsDir, "quickjs.h")).maxOfOrNull { it.lastModified() } ?: 0L
        if (outLib.isFile && outLib.length() > 0L && outLib.lastModified() >= newestSrc) {
            return outLib
        }

        val javaHomeProp = System.getProperty("java.home") ?: "."
        val javaHome =
            File(javaHomeProp).let { home ->
                if (File(home, "include/jni.h").isFile) home
                else if (home.parentFile != null && File(home.parentFile, "include/jni.h").isFile) {
                    home.parentFile
                } else {
                    home
                }
            }
        val includeDir = File(javaHome, "include")
        val platformIncludeDir = File(includeDir, if (isMac) "darwin" else "linux")
        require(File(includeDir, "jni.h").isFile) {
            "JNI headers not found under ${includeDir.absolutePath}"
        }

        val tmpOut = File(outDir, "libpurejs_host.${System.nanoTime()}.$ext")
        val cmd =
            buildList {
                add("cc")
                add("-std=c11")
                add("-O2")
                add("-fPIC")
                if (isMac) add("-dynamiclib") else add("-shared")
                add("-DQUICKJS_NG_BUILD")
                add("-D_GNU_SOURCE")
                add("-Wno-unused-parameter")
                add("-Wno-sign-compare")
                add("-Wno-missing-field-initializers")
                add("-I${includeDir.absolutePath}")
                add("-I${platformIncludeDir.absolutePath}")
                add("-I${quickjsDir.absolutePath}")
                sources.forEach { add(it.absolutePath) }
                add("-o")
                add(tmpOut.absolutePath)
                add("-lm")
                if (!isMac) add("-lpthread")
            }
        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val output = proc.inputStream.bufferedReader().readText()
        val exitCode = proc.waitFor()
        if (exitCode != 0 || !tmpOut.isFile) {
            tmpOut.delete()
            throw QuickJsException(
                "Failed to compile host QuickJS-ng test library (exit=$exitCode): $output"
            )
        }
        tmpOut.renameTo(outLib)
        return outLib
    }

    private fun locateQuickJsDir(appDir: File): File {
        val fromProp = System.getProperty("purevideo.quickjs.dir")?.takeIf { it.isNotBlank() }?.let(::File)
        val candidates =
            listOfNotNull(
                fromProp,
                File(appDir, "build/generated/quickjs-ng/v0.19.0"),
            )
        return candidates.firstOrNull { File(it, "quickjs-amalgam.c").isFile && File(it, "quickjs.h").isFile }
            ?: error(
                "QuickJS-ng amalgamation sources not found (checked ${candidates.joinToString { it.absolutePath }}). " +
                    "Run ./gradlew :app:prepareQuickJsSource first."
            )
    }

    private fun locateCppDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val candidates =
            listOf(
                File(cwd, "src/main/cpp"),
                File(cwd, "app/src/main/cpp"),
                File(cwd.parentFile ?: cwd, "app/src/main/cpp"),
            )
        return candidates.firstOrNull { File(it, "pure_js_jni.c").isFile }
            ?: error("Could not locate app/src/main/cpp from ${cwd.absolutePath}")
    }

    @JvmStatic
    external fun nativeCreate(
        hostCallback: HostBridgeCallback,
        memoryLimitBytes: Long,
        maxStackBytes: Long,
    ): Long

    @JvmStatic
    external fun nativeEval(
        handlePtr: Long,
        codeBytes: ByteArray,
        filename: String,
        timeoutMs: Long,
    ): ByteArray

    @JvmStatic
    external fun nativeDestroy(handlePtr: Long)
}

/**
 * Thread-confined QuickJS-ng engine wrapper. QuickJS runtimes require single-thread affinity;
 * every eval/destroy runs on a dedicated daemon worker thread so callers from IO/Main coroutines
 * stay completely race-free.
 */
class QuickJsEngine(
    callback: HostBridgeCallback,
    memoryLimitBytes: Long = 96L * 1024L * 1024L,
    maxStackBytes: Long = 4L * 1024L * 1024L,
) : JsEngine {
    private val closed = AtomicBoolean(false)
    private val executor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "PureVideo-QuickJS").apply { isDaemon = true }
        }
    private val handle: Long

    init {
        QuickJsNativeBridge.ensureLoaded()
        handle =
            executor
                .submit(
                    Callable {
                        QuickJsNativeBridge.nativeCreate(callback, memoryLimitBytes, maxStackBytes)
                    }
                )
                .get()
        if (handle == 0L) {
            executor.shutdownNow()
            throw QuickJsException("Failed to initialize QuickJS-ng runtime")
        }
    }

    override fun eval(script: String, filename: String, timeoutMs: Long): String {
        check(!closed.get()) { "QuickJsEngine already closed" }
        return try {
            executor
                .submit(
                    Callable {
                        if (closed.get()) throw QuickJsException("QuickJsEngine closed")
                        val outBytes =
                            QuickJsNativeBridge.nativeEval(
                                handlePtr = handle,
                                codeBytes = script.toByteArray(Charsets.UTF_8),
                                filename = filename,
                                timeoutMs = timeoutMs,
                            )
                        outBytes.toString(Charsets.UTF_8)
                    }
                )
                .get()
        } catch (e: java.util.concurrent.ExecutionException) {
            val cause = e.cause
            if (cause is QuickJsException) throw cause
            throw QuickJsException(cause?.message ?: "QuickJS evaluation failed", cause)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching {
            executor.submit { QuickJsNativeBridge.nativeDestroy(handle) }.get()
        }
        executor.shutdown()
    }
}

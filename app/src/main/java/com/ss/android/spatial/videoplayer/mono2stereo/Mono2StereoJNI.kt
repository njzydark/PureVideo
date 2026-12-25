package com.ss.android.spatial.videoplayer.mono2stereo

import android.hardware.HardwareBuffer
import android.view.Surface

/**
 * PureVideo native JNI binding for the B3110 Mono2Stereo pipeline.
 *
 * The package/class/callback names and method signatures MUST stay byte-for-byte compatible with
 * the native symbol table (`Java_com_ss_android_spatial_videoplayer_mono2stereo_Mono2StereoJNI_*`).
 */
class Mono2StereoJNI {
    interface ProcessCallback {
        fun onProcessResult(frameIdx: Int, resultData: ByteArray)
    }

    interface TrackerCallback {
        fun onTrackerEvent(eventName: String, eventData: String)
    }

    external fun tryStartMono2StereoPipeline(
        configPath: String,
        adspLibPath: String,
        inferencePath: String,
    ): Int

    external fun stopMono2StereoPipeline(release_model: Boolean): Int

    external fun procMono2StereoPipeline(
        frameIdx: Int,
        imgData: ByteArray,
        width: Int,
        height: Int,
        mode: Float,
        seek: Int,
        min_idx: Int,
        frame_rate: Float,
        javaHardwareBuffer: HardwareBuffer,
        javaHardwareBufferOut: HardwareBuffer?,
        frameMetadataJson: String?,
    ): Int

    external fun setProcessCallback(callback: ProcessCallback?)

    external fun procMono2StereoTracker(callback: TrackerCallback?)

    external fun sendNotificationMessage(
        action: String,
        id: Int,
        value1: String,
        value2: Int,
        ext: String,
    ): Int

    external fun threadSafeResetQueue(reset_type: Int): Int

    external fun setStringOption(key: String, value: String): Int

    external fun createBlit2Surface(surface: Surface, targetWidth: Int, targetHeight: Int): Long

    external fun destroyBlit2Surface(handle: Long): Int

    external fun renderBlit2Surface(
        handle: Long,
        leftBuffer: HardwareBuffer,
        rightBuffer: HardwareBuffer?,
        viewportWidth: Int,
        viewportHeight: Int,
        sbs: Boolean,
        frameMetadataJson: String?,
    ): Int

    external fun setupSurface(surface: Surface?, targetWidth: Int, targetHeight: Int): Int

    companion object {
        init {
            System.loadLibrary("mono2stereo_jni")
            System.loadLibrary("mono2stereo_module")
        }
    }
}

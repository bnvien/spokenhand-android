package org.webrtc

import android.media.MediaCodecInfo

/** Lab only: the emulator has no H.264 encoder in hardware, so the call's video line uses Android's own software one. */
class LabEncoders : VideoEncoderFactory {
    override fun createEncoder(info: VideoCodecInfo): VideoEncoder? =
        if (!info.name.equals("H264", true)) null
        else HardwareVideoEncoder(MediaCodecWrapperFactoryImpl(), "c2.android.avc.encoder", VideoCodecMimeType.H264, null,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar, info.params, 3_600, 0, BaseBitrateAdjuster(), null)

    override fun getSupportedCodecs() = arrayOf(H264Utils.DEFAULT_H264_BASELINE_PROFILE_CODEC)
}

package com.starchord.app.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Bit-perfect passthrough Media3 [BaseAudioProcessor] applying real-time stereo L/R channel balance
 * without requiring any audio recording permission. When balance is centered (0), samples pass
 * straight through untouched.
 */
@OptIn(UnstableApi::class)
class AudioSpectrumProcessor : BaseAudioProcessor() {

    private var channelCount = 2
    private var encoding = C.ENCODING_PCM_16BIT

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val enc = inputAudioFormat.encoding
        if (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        channelCount = inputAudioFormat.channelCount.coerceAtLeast(1)
        encoding = enc
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val balance = PlaybackServiceBridge.stereoBalanceValue
        val outputBuffer = replaceOutputBuffer(remaining)

        if (channelCount == 2 && abs(balance) >= 0.005f) {
            val leftGain = if (balance > 0f) (1f - balance).coerceIn(0f, 1f) else 1f
            val rightGain = if (balance < 0f) (1f + balance).coerceIn(0f, 1f) else 1f
            if (encoding == C.ENCODING_PCM_FLOAT) {
                while (inputBuffer.remaining() >= 8) {
                    val l = (inputBuffer.getFloat() * leftGain).coerceIn(-1f, 1f)
                    val r = (inputBuffer.getFloat() * rightGain).coerceIn(-1f, 1f)
                    outputBuffer.putFloat(l)
                    outputBuffer.putFloat(r)
                }
            } else {
                while (inputBuffer.remaining() >= 4) {
                    val l = (inputBuffer.getShort() * leftGain).roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    val r = (inputBuffer.getShort() * rightGain).roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    outputBuffer.putShort(l)
                    outputBuffer.putShort(r)
                }
            }
            if (inputBuffer.hasRemaining()) {
                outputBuffer.put(inputBuffer)
            }
        } else {
            outputBuffer.put(inputBuffer)
        }
        outputBuffer.flip()
    }
}

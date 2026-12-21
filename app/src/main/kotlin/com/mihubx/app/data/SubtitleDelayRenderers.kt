@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package com.mihubx.app.data

import android.content.Context
import android.os.Looper
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.text.TextOutput
import java.util.concurrent.atomic.AtomicLong

/** Applies an item-scoped subtitle delay to decoded text cues without rebuilding the media item. */
class SubtitleDelayRenderersFactory(
    context: Context,
    private val delayUs: AtomicLong,
) : DefaultRenderersFactory(context) {
    init {
        setEnableDecoderFallback(true)
    }

    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>,
    ) {
        super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, out)
        val index = out.lastIndex
        if (index >= 0) out[index] = SubtitleDelayRenderer(out[index], delayUs)
    }
}

private class SubtitleDelayRenderer(
    renderer: Renderer,
    private val delayUs: AtomicLong,
) : ForwardingRenderer(renderer) {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        val shiftedPositionUs = (positionUs - delayUs.get()).coerceAtLeast(0L)
        super.render(shiftedPositionUs, elapsedRealtimeUs)
    }
}

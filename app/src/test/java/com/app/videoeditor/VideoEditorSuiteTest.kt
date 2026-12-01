@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.app.videoeditor

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.effect.Presentation
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VideoEditorSuiteTest {

    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun viewModelFactory_instantiatesEditorViewModelViaReflection() {
        val factory = androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.getInstance(app)
        val vm = factory.create(EditorViewModel::class.java)
        assertNotNull(vm)
        vm.player.release()
        vm.pipPlayer.release()
    }

    @Test
    fun modelSerialization_roundTripsClipPipAudioKeyframesAndCaptions() {
        val layer = TextLayer(
            id = 10L,
            text = "Flagship Video Studio",
            color = 0xFFFFE600.toInt(),
            scale = 1.4f,
            x = 0.1f,
            y = -0.65f,
            bold = true,
            background = true,
            outlineWidth = 4f,
            shadowEnabled = true,
            font = 2,
            startFrac = 0.1f,
            endFrac = 0.85f,
            anim = TextAnim.Typewriter,
            template = CaptionTemplate.KaraokeHighlight,
            words = SrtCodec.buildWordTimings("Flagship Video Studio")
        )
        val clip = Clip(
            id = 1L,
            uri = Uri.parse("content://media/video/1"),
            durationMs = 12_000L,
            width = 1920,
            height = 1080,
            startMs = 1_000L,
            endMs = 9_000L,
            speed = 1.5f,
            blur = 0.25f,
            sharpen = 0.4f,
            glow = 0.3f,
            vignette = 0.5f,
            shadows = -0.2f,
            highlights = 0.15f,
            chromaKeyEnabled = true,
            maskShape = MaskShape.RoundedRect,
            lutPath = "/tmp/film.cube",
            lutName = "Film2383",
            lutIntensity = 0.8f,
            filter = Filter.TealOrange,
            transitionType = TransitionType.SlideLeft,
            transitionMs = 500L,
            groupId = 99L,
            layers = listOf(layer),
            keyframes = listOf(
                Keyframe(0f, x = -0.5f, scale = 0.8f, opacity = 0.2f, ease = Ease.EaseIn),
                Keyframe(1f, x = 0f, scale = 1.2f, opacity = 1f, ease = Ease.Smooth)
            )
        )
        val restoredClip = clipFromJson(clip.toJson())
        assertEquals(clip.id, restoredClip.id)
        assertEquals(clip.startMs, restoredClip.startMs)
        assertEquals(clip.endMs, restoredClip.endMs)
        assertEquals(clip.blur, restoredClip.blur, 0.001f)
        assertEquals(clip.transitionType, restoredClip.transitionType)
        assertEquals(clip.groupId, restoredClip.groupId)
        assertEquals(clip.lutName, restoredClip.lutName)
        assertEquals(1, restoredClip.layers.size)
        assertEquals(3, restoredClip.layers.first().words.size)
        assertEquals(2, restoredClip.keyframes.size)

        val pip = PipClip(
            id = 20L,
            uri = Uri.parse("content://media/video/pip"),
            label = "ReactionCam",
            durationMs = 8_000L,
            width = 1080,
            height = 1920,
            startMs = 500L,
            endMs = 5_500L,
            offsetMs = 1_200L,
            x = -0.45f,
            y = 0.4f,
            scale = 0.38f,
            rotation = -12f,
            opacity = 0.9f,
            zIndex = 2,
            borderWidth = 0.02f,
            cornerRadius = 0.15f,
            shadowEnabled = true,
            chromaKeyEnabled = true,
            blendMode = BlendModeType.Screen,
            keyframes = listOf(Keyframe(0f, scale = 0.8f), Keyframe(1f, scale = 1.1f))
        )
        val restoredPip = pipFromJson(pip.toJson())
        assertEquals(pip.label, restoredPip.label)
        assertEquals(pip.zIndex, restoredPip.zIndex)
        assertEquals(pip.offsetMs, restoredPip.offsetMs)
        assertEquals(pip.blendMode, restoredPip.blendMode)
        assertEquals(2, restoredPip.keyframes.size)

        val audio = AudioTrack(
            id = 30L,
            uri = Uri.parse("content://media/audio/1"),
            name = "Ambient.mp3",
            volume = 0.85f,
            offsetMs = 500L,
            fadeInMs = 400L,
            fadeOutMs = 600L,
            noiseReduction = 0.4f,
            voiceEnhance = true,
            duckingAmount = 0.5f,
            eqBassDb = 3f,
            eqMidDb = -2f,
            eqTrebleDb = 4f,
            volumePoints = listOf(VolumePoint(0f, 0.5f), VolumePoint(1f, 1.2f)),
            isVoiceover = false
        )
        val restoredAudio = audioFromJson(audio.toJson())
        assertEquals(audio.fadeInMs, restoredAudio.fadeInMs)
        assertEquals(audio.duckingAmount, restoredAudio.duckingAmount, 0.001f)
        assertEquals(audio.eqBassDb, restoredAudio.eqBassDb, 0.001f)
        assertEquals(2, restoredAudio.volumePoints.size)
    }

    @Test
    fun keyframesAndVolumeInterpolation_respectsEasingAndBounds() {
        val kfs = listOf(
            Keyframe(0f, x = 0f, scale = 1f, rotation = 0f, opacity = 0f, ease = Ease.Linear),
            Keyframe(1f, x = 1f, scale = 2f, rotation = 90f, opacity = 1f, ease = Ease.Linear)
        )
        val mid = interpKeyframes(kfs, 0.5f)
        assertEquals(0.5f, mid.x, 0.001f)
        assertEquals(1.5f, mid.scale, 0.001f)
        assertEquals(45f, mid.rotation, 0.001f)
        assertEquals(0.5f, mid.opacity, 0.001f)

        val pts = listOf(VolumePoint(0f, 0.2f), VolumePoint(1f, 1.0f))
        assertEquals(0.6f, interpVolume(pts, 0.5f, 1f), 0.001f)
        assertEquals(0.3f, interpVolume(pts, 0.5f, 0.5f), 0.001f)
    }

    @Test
    fun pipOverlaySettings_animatesAndHidesOutsideActiveWindow() {
        val pip = PipClip(
            id = 5L,
            uri = Uri.parse("content://media/video/pip"),
            durationMs = 6_000L,
            width = 1280,
            height = 720,
            startMs = 0L,
            endMs = 4_000L,
            offsetMs = 2_000L,
            x = 0.4f,
            y = 0.3f,
            scale = 0.5f,
            rotation = 10f,
            opacity = 0.8f,
            keyframes = listOf(
                Keyframe(0f, x = 0f, y = 0f, scale = 1f, rotation = 0f, opacity = 1f, ease = Ease.Linear),
                Keyframe(1f, x = 0.2f, y = -0.2f, scale = 1.5f, rotation = 20f, opacity = 0.5f, ease = Ease.Linear)
            )
        )
        // Before offset -> invisible
        val before = evaluatePipOverlaySettings(pip, 1_000_000L)
        assertEquals(0f, before.alphaScale, 0.001f)

        // Midpoint (offset 2s + 2s = 4s)
        val mid = evaluatePipOverlaySettings(pip, 4_000_000L)
        assertEquals(0.5f, mid.backgroundFrameAnchor.first, 0.01f)
        assertEquals(0.2f, mid.backgroundFrameAnchor.second, 0.01f)
        assertEquals(0.625f, mid.scale.first, 0.01f)
        assertEquals(20f, mid.rotationDegrees, 0.01f)
        assertEquals(0.6f, mid.alphaScale, 0.01f)

        // After end -> invisible
        val after = evaluatePipOverlaySettings(pip, 7_000_000L)
        assertEquals(0f, after.alphaScale, 0.001f)
    }

    @Test
    fun buildComposition_attachesPipOverlaysDirectlyToMainSequenceAndRendersStyledPipFrames() {
        val mainClip = Clip(
            id = 1L,
            uri = Uri.parse("content://media/video/main"),
            durationMs = 10_000L,
            width = 1920,
            height = 1080,
            transitionType = TransitionType.Crossfade,
            transitionMs = 500L
        )
        val pip1 = PipClip(
            id = 2L,
            uri = Uri.parse("content://media/video/pip1"),
            durationMs = 4_000L,
            width = 720,
            height = 1280,
            offsetMs = 2_000L,
            zIndex = 2
        )
        // Even if offsetMs >= totalMs (e.g. playhead was at end of timeline), it must be clamped to 0L and rendered
        val pip2 = PipClip(
            id = 3L,
            uri = Uri.parse("content://media/image/logo"),
            durationMs = 6_000L,
            width = 512,
            height = 512,
            startMs = 0L,
            endMs = 3_000L,
            offsetMs = 10_000L,
            isImage = true,
            zIndex = 1
        )
        val audio = AudioTrack(
            id = 4L,
            uri = Uri.parse("content://media/audio/bgm"),
            name = "BGM",
            volume = 0.7f,
            fadeInMs = 300L,
            fadeOutMs = 500L,
            duckingAmount = 0.5f
        )

        val fallbackBmp = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.RED)
        }

        val comp = buildComposition(
            ctx = app,
            clips = listOf(mainClip),
            presentation = Presentation.createForWidthAndHeight(1920, 1080, Presentation.LAYOUT_SCALE_TO_FIT),
            outputWidth = 1920,
            outputHeight = 1080,
            tracks = listOf(audio),
            pipClips = listOf(pip2, pip1),
            fps = 60,
            pipFallbacks = mapOf(pip1.id to fallbackBmp, pip2.id to fallbackBmp)
        )

        // Single video sequence (mainSequence) + 1 audio sequence = 2 sequences (avoids DefaultVideoCompositor ColorInfo crashes)
        assertEquals(2, comp.sequences.size)
        val mainEditedItem = comp.sequences[0].editedMediaItems.first()
        assertTrue(
            "Main video clip must include OverlayEffect for PiP tracks",
            mainEditedItem.effects.videoEffects.any { it is androidx.media3.effect.OverlayEffect }
        )

        // Verify styled PiP bitmap rendering and chroma key transparency
        val styledBmp = renderStyledPipBitmap(fallbackBmp, pip1, 240, 426)
        assertEquals(240, styledBmp.width)
        assertEquals(426, styledBmp.height)
        val centerPixel = styledBmp.getPixel(120, 213)
        assertTrue("Center pixel of styled PiP frame must be opaque", Color.alpha(centerPixel) > 200)

        // Verify createPipBitmapOverlay produces visible OverlaySettings and valid frames during active window
        val pipOverlay = createPipBitmapOverlay(
            ctx = app,
            pip = pip1,
            effectiveOffsetMs = 2_000L,
            clipTimelineStartMs = 0L,
            outputWidth = 1920,
            outputHeight = 1080,
            fallbackBitmap = fallbackBmp
        ) as androidx.media3.effect.BitmapOverlay
        pipOverlay.configure(androidx.media3.common.util.Size(1920, 1080))
        // First frame at 0us sets baseTs = 0; at 2.5s (2_500_000us) PiP is active
        pipOverlay.getOverlaySettings(0L)
        val activeSettings = pipOverlay.getOverlaySettings(2_500_000L)
        assertTrue("PiP must be visible at 2.5s", activeSettings.alphaScale > 0.9f)
        val frameBmp = pipOverlay.getBitmap(2_500_000L)
        assertNotNull(frameBmp)
        assertTrue(frameBmp.width > 0 && frameBmp.height > 0)
        pipOverlay.release()
    }

    @Test
    fun srtCodec_parsesAndExportsAccurateTimestampsAndWordTimings() {
        val sampleSrt = """
            1
            00:00:01,250 --> 00:00:03,750
            Hello Android creators

            2
            00:00:04,000 --> 00:00:06,500
            Multi-track PiP export works
        """.trimIndent()

        val parsed = SrtCodec.parse(sampleSrt)
        assertEquals(2, parsed.size)
        assertEquals(1_250L, parsed[0].startMs)
        assertEquals(3_750L, parsed[0].endMs)
        assertEquals("Hello Android creators", parsed[0].text)

        val words = SrtCodec.buildWordTimings(parsed[0].text)
        assertEquals(3, words.size)
        assertEquals(0f, words.first().startFrac, 0.001f)
        assertEquals(1f, words.last().endFrac, 0.001f)

        val exported = SrtCodec.format(parsed)
        assertTrue(exported.contains("00:00:01,250 --> 00:00:03,750"))
        assertTrue(exported.contains("Multi-track PiP export works"))
    }

    @Test
    fun lutParser_parsesValidCube3DLutAndBuildsRgbaStrip() {
        val cube = buildString {
            appendLine("TITLE \"Identity2\"")
            appendLine("LUT_3D_SIZE 2")
            for (b in 0..1) for (g in 0..1) for (r in 0..1) {
                appendLine("$r.0 $g.0 $b.0")
            }
        }
        val lut = LutParser.parseCube(cube, "Identity2")
        assertNotNull(lut)
        assertEquals(2, lut!!.size)
        assertEquals(2 * 2 * 2 * 3, lut.data.size)

        val rgba = LutParser.toRgbaBytes(lut)
        // width = 2*2 = 4, height = 2, 4 bytes per pixel = 32 bytes
        assertEquals(32, rgba.size)
        assertNull(LutParser.parseCube("NOT A LUT"))
    }

    @Test
    fun studioAudioProcessor_appliesFadeInDuckingAndEqToPcmBuffer() {
        val proc = StudioAudioProcessor(
            totalDurationMs = 1000L,
            baseVolume = 1f,
            fadeInMs = 500L,
            fadeOutMs = 0L,
            duckingAmount = 0.5f,
            duckWindows = listOf(DuckWindow(0L, 1000L)),
            eqBassDb = 3f
        )
        assertFalse(proc.isNoOp())
        val fmt = AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_16BIT)
        proc.configure(fmt)
        proc.flush()

        val frames = 1000
        val input = ByteBuffer.allocateDirect(frames * 2).order(ByteOrder.nativeOrder())
        repeat(frames) { input.putShort(16000) }
        input.flip()

        proc.queueInput(input)
        val out = proc.output
        assertEquals(frames * 2, out.remaining())

        // First sample should be near 0 because of fade-in envelope
        val firstSample = abs(out.short.toInt())
        assertTrue("Expected fade-in sample near zero, got $firstSample", firstSample < 500)
    }

    @Test
    fun mediaAnalyzer_detectsSilencesHighlightsAndHorizontalSaliency() {
        // 30 buckets * 100ms = 3.0s audio: loud (0..0.9s), silent (1.0..1.9s), loud spike (2.0..2.9s)
        val peaks = FloatArray(30) { i ->
            when {
                i in 10..18 -> 0.04f
                i == 24 -> 0.96f
                else -> 0.45f
            }
        }
        val silences = MediaAnalyzer.detectSilencesFromPeaks(peaks)
        assertEquals(1, silences.size)
        assertEquals(1000L, silences[0].startMs)
        assertEquals(1900L, silences[0].endMs)

        val highlights = MediaAnalyzer.detectHighlightsFromPeaks(peaks)
        assertEquals(1, highlights.size)
        assertEquals(2400L, highlights[0].timeMs)

        // Bright vertical stripe on the right side -> saliency center should shift > 0.5
        val bmp = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.BLACK)
        for (y in 0 until 20) for (x in 28 until 34) bmp.setPixel(x, y, Color.WHITE)
        val center = MediaAnalyzer.horizontalSaliencyCenter(bmp)
        bmp.recycle()
        assertTrue("Expected right-weighted saliency > 0.6, got $center", center > 0.6f)
    }

    @Test
    fun exportValidator_rejectsMissingOrEmptyOutputFiles() {
        val missing = File(app.cacheDir, "does_not_exist_${System.nanoTime()}.mp4")
        val resMissing = ExportValidator.validate(missing)
        assertFalse(resMissing.valid)
        assertFalse(resMissing.hasVideo)

        val empty = File(app.cacheDir, "empty_${System.nanoTime()}.mp4").apply { writeBytes(ByteArray(0)) }
        val resEmpty = ExportValidator.validate(empty)
        assertFalse(resEmpty.valid)
        empty.delete()
    }

    @Test
    fun capCutTimelineOperations_extractAudioAndTrackMuteWorkAcrossMainAndPipTracks() {
        val factory = androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.getInstance(app)
        val vm = factory.create(EditorViewModel::class.java)
        try {
            val mainClip = Clip(
                id = 100L,
                uri = Uri.parse("content://media/video/main1"),
                durationMs = 8_000L,
                width = 1920,
                height = 1080,
                startMs = 0L,
                endMs = 8_000L,
                volume = 1.1f
            )
            vm.clips = listOf(mainClip)
            vm.selectedId = mainClip.id

            val pip = PipClip(
                id = 200L,
                uri = Uri.parse("content://media/video/pip_audio"),
                label = "Reaction",
                durationMs = 6_000L,
                width = 1080,
                height = 1920,
                startMs = 0L,
                endMs = 6_000L,
                offsetMs = 1_000L,
                volume = 0.9f,
                muted = false
            )
            vm.pipClips = listOf(pip)
            vm.selectedPipId = pip.id

            // Extract audio from PiP video into an independent Audio Studio track
            vm.extractAudioFromSelectedPip()
            assertEquals(1, vm.audioTracks.size)
            assertEquals(1_000L, vm.audioTracks.first().offsetMs)
            assertEquals(0.9f, vm.audioTracks.first().volume, 0.01f)
            assertTrue("Source PiP must be muted after extracting audio", vm.pipClips.first().muted)

            // Extract audio from Main clip into an independent Audio Studio track
            vm.extractAudioFromSelectedClip()
            assertEquals(2, vm.audioTracks.size)
            assertTrue("Source main clip must be muted after extracting audio", vm.clips.first().muted)

            // Toggle mute all main clips (unmutes since all were muted)
            vm.toggleMuteAllMainClips()
            assertFalse(vm.clips.first().muted)
            vm.toggleMuteAllMainClips()
            assertTrue(vm.clips.first().muted)
        } finally {
            vm.player.release()
            vm.pipPlayer.release()
        }
    }
}


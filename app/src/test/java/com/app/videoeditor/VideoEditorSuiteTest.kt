package com.app.videoeditor

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Codec
import androidx.test.core.app.ApplicationProvider
import com.app.videoeditor.ui.DockCategory
import com.app.videoeditor.ui.InspectorDetent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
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
    fun mainActivityLaunch_completesWithoutSnapshotIllegalState() {
        val controller = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup()
        Thread.sleep(200)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertNotNull(controller.get())
        controller.pause().stop().destroy()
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

    @Test
    fun schemaV2AndBezierKeyframes_roundTripAndInterpolateCorrectly() {
        val layer = TextLayer(
            id = 55L,
            text = "Title\nSubtitle",
            color = 0xFFFF0000.toInt(),
            letterSpacing = 0.15f,
            lineSpacing = 1.4f,
            alignment = 2,
            rotation = -15f,
            gradientEndColor = 0xFF00FFFF.toInt()
        )
        val clip = Clip(
            id = 77L,
            uri = Uri.parse("content://media/video/77"),
            durationMs = 10_000L,
            width = 1920,
            height = 1080,
            exposure = 0.4f,
            whites = 0.2f,
            blacks = -0.3f,
            vibrance = 0.5f,
            tint = -0.25f,
            gamma = 1.3f,
            grain = 0.35f,
            colorFade = 0.2f,
            chromaticAberration = 0.4f,
            pixelation = 0.15f,
            glitch = 0.3f,
            lightLeak = 0.6f,
            posterize = 0.25f,
            maskShape = MaskShape.LinearGrad,
            maskInverted = true,
            maskExpansion = 0.12f,
            transitionType = TransitionType.SpinIn,
            transitionMs = 600L,
            layers = listOf(layer),
            keyframes = listOf(
                Keyframe(0f, x = -0.5f, ease = Ease.Bezier, cx1 = 0.1f, cy1 = 0.9f, cx2 = 0.2f, cy2 = 1f),
                Keyframe(1f, x = 0.5f, ease = Ease.Bezier)
            )
        )
        val restored = clipFromJson(clip.toJson())
        assertEquals(clip.exposure, restored.exposure, 0.001f)
        assertEquals(clip.whites, restored.whites, 0.001f)
        assertEquals(clip.blacks, restored.blacks, 0.001f)
        assertEquals(clip.vibrance, restored.vibrance, 0.001f)
        assertEquals(clip.tint, restored.tint, 0.001f)
        assertEquals(clip.gamma, restored.gamma, 0.001f)
        assertEquals(clip.grain, restored.grain, 0.001f)
        assertEquals(clip.colorFade, restored.colorFade, 0.001f)
        assertEquals(clip.chromaticAberration, restored.chromaticAberration, 0.001f)
        assertEquals(clip.pixelation, restored.pixelation, 0.001f)
        assertEquals(clip.glitch, restored.glitch, 0.001f)
        assertEquals(clip.lightLeak, restored.lightLeak, 0.001f)
        assertEquals(clip.posterize, restored.posterize, 0.001f)
        assertEquals(MaskShape.LinearGrad, restored.maskShape)
        assertTrue(restored.maskInverted)
        assertEquals(0.12f, restored.maskExpansion, 0.001f)
        assertEquals(TransitionType.SpinIn, restored.transitionType)

        val restoredLayer = restored.layers.first()
        assertEquals(0.15f, restoredLayer.letterSpacing, 0.001f)
        assertEquals(1.4f, restoredLayer.lineSpacing, 0.001f)
        assertEquals(2, restoredLayer.alignment)
        assertEquals(-15f, restoredLayer.rotation, 0.001f)
        assertEquals(0xFF00FFFF.toInt(), restoredLayer.gradientEndColor)

        val audio = AudioTrack(
            id = 88L,
            uri = Uri.parse("content://media/audio/88"),
            name = "SFX",
            muted = true,
            solo = true,
            pitch = 1.25f,
            speed = 1.1f,
            pan = -0.6f,
            echoAmount = 0.45f,
            delayMs = 120L
        )
        val restoredAudio = audioFromJson(audio.toJson())
        assertTrue(restoredAudio.muted)
        assertTrue(restoredAudio.solo)
        assertEquals(1.25f, restoredAudio.pitch, 0.001f)
        assertEquals(1.1f, restoredAudio.speed, 0.001f)
        assertEquals(-0.6f, restoredAudio.pan, 0.001f)
        assertEquals(0.45f, restoredAudio.echoAmount, 0.001f)
        assertEquals(120L, restoredAudio.delayMs)

        // Cubic Bezier curve check: ease-out curve (cx1=0.1, cy1=0.9, cx2=0.2, cy2=1.0) rises above linear 0.5
        assertEquals(0f, evalCubicBezier(0f, 0.1f, 0.9f, 0.2f, 1f), 0.001f)
        assertEquals(1f, evalCubicBezier(1f, 0.1f, 0.9f, 0.2f, 1f), 0.001f)
        val midBezier = evalCubicBezier(0.5f, 0.1f, 0.9f, 0.2f, 1f)
        assertTrue("Expected ease-out Bezier > 0.7 at t=0.5, got $midBezier", midBezier > 0.7f)
        val kfMid = interpKeyframes(restored.keyframes, 0.5f)
        assertTrue(kfMid.x > 0.3f)
    }

    @Test
    fun studioHelpers_backupMediaLibraryExportHistoryAndSizeEstimate() {
        val dir = File(app.cacheDir, "studio_helpers_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            val rawProj = """{"schemaVersion":2,"name":"Demo","clips":[]}"""
            val backup = ProjectBackupCodec.exportBackupJson(rawProj)
            assertTrue(backup.contains("com.app.videoeditor.project_backup"))
            val imported = ProjectBackupCodec.importBackupJson(backup)
            assertNotNull(imported)
            assertTrue(imported!!.contains("Demo"))
            assertNull(ProjectBackupCodec.importBackupJson("{\"hello\":\"world\"}"))

            val entries = listOf(
                MediaLibraryEntry("content://a", "Intro Drone", MediaItemType.Video, 4000L, 1920, 1080, 10L, false),
                MediaLibraryEntry("content://b", "Voice Track", MediaItemType.Audio, 8000L, 0, 0, 20L, true)
            )
            MediaLibraryStore.save(dir, entries)
            val loadedLib = MediaLibraryStore.load(dir)
            assertEquals(2, loadedLib.size)
            assertEquals(1, MediaLibraryStore.filterEntries(loadedLib, "drone").size)
            assertEquals(1, MediaLibraryStore.filterEntries(loadedLib, "", typeFilter = MediaItemType.Audio, favoritesOnly = true).size)

            val history = listOf(ExportHistoryEntry(1L, "Demo", "content://out.mp4", "1080p • 5 MB", 100L))
            ExportHistoryStore.save(dir, history)
            assertEquals(1, ExportHistoryStore.load(dir).size)

            val est = estimateExportBytes(totalMs = 10_000L, bitrateBps = 8_000_000)
            // 10s * (8Mbps + 192kbps) / 8 = 10,240,000 bytes
            assertTrue(est in 10_000_000L..10_500_000L)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun glEffectsTransitionsBackgroundOverlayAndCaptions_respectProSettings() {
        assertTrue(CinematicGradeGlEffect().isNoOp(1920, 1080))
        assertFalse(CinematicGradeGlEffect(exposure = 0.25f).isNoOp(1920, 1080))
        assertFalse(CinematicGradeGlEffect(glitch = 0.3f).isNoOp(1920, 1080))
        assertFalse(CinematicGradeGlEffect(maskShape = MaskShape.RadialGrad).isNoOp(1920, 1080))

        val clip = Clip(
            id = 1L,
            uri = Uri.parse("content://media/video/1"),
            durationMs = 5_000L,
            width = 1920,
            height = 1080,
            brightness = 0.3f,
            filter = Filter.Kodak,
            exposure = 0.4f,
            transitionType = TransitionType.WipeLeft,
            transitionMs = 400L
        )
        val gradedEffects = buildVideoEffects(
            ctx = app,
            c = clip,
            presentation = null,
            forExport = true,
            bypassGrading = false
        )
        val bypassedEffects = buildVideoEffects(
            ctx = app,
            c = clip,
            presentation = null,
            forExport = true,
            bypassGrading = true
        )
        assertTrue(gradedEffects.any { it is CinematicGradeGlEffect })
        assertFalse(bypassedEffects.any { it is CinematicGradeGlEffect })
        assertTrue(gradedEffects.size > bypassedEffects.size)

        // CanvasBackground overlay only renders when mode != Black and aspect mismatches
        assertNull(createCanvasBackgroundOverlay(clip, 1920, 1080, CanvasBackground(CanvasBackgroundMode.Black)))
        assertNull(createCanvasBackgroundOverlay(clip, 1920, 1080, CanvasBackground(CanvasBackgroundMode.Gradient)))
        val gradOverlay = createCanvasBackgroundOverlay(
            clip,
            1080,
            1920,
            CanvasBackground(CanvasBackgroundMode.Gradient, 0xFF112233.toInt(), 0xFF050608.toInt())
        ) as? androidx.media3.effect.BitmapOverlay
        assertNotNull(gradOverlay)
        val matteBmp = gradOverlay!!.getBitmap(0L)
        assertEquals(1080, matteBmp.width)
        assertEquals(1920, matteBmp.height)
        gradOverlay.release()
        assertNotNull(createCanvasBackgroundOverlay(clip, 1080, 1920, CanvasBackground(CanvasBackgroundMode.Solid, 0xFF112233.toInt())))

        // Rich caption bitmap with gradient, spacing, and alignment
        val styledLayer = TextLayer(
            id = 2L,
            text = "Line One\nSecond",
            color = 0xFFFFFFFF.toInt(),
            gradientEndColor = 0xFF5B8CFF.toInt(),
            letterSpacing = 0.1f,
            lineSpacing = 1.3f,
            alignment = 0,
            rotation = 12f
        )
        val bmp = CaptionBitmapFactory.render(app, styledLayer)
        assertTrue(bmp.width >= 32 && bmp.height >= 32)
        bmp.recycle()
        val bmpRight = CaptionBitmapFactory.render(app, styledLayer.copy(alignment = 2))
        assertTrue(bmpRight.width >= 32 && bmpRight.height >= 32)
        bmpRight.recycle()
    }

    @Test
    fun audioProcessorPanEcho_andCompositionSoloMuteVisibilityAndTransmux() {
        val panRightProc = StudioAudioProcessor(
            totalDurationMs = 1000L,
            pan = 1f,
            echoAmount = 0.4f
        )
        assertFalse(panRightProc.isNoOp())
        panRightProc.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        panRightProc.flush()

        val frames = 200
        val input = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        repeat(frames) {
            input.putShort(12000) // L
            input.putShort(12000) // R
        }
        input.flip()
        panRightProc.queueInput(input)
        val out = panRightProc.output
        assertEquals(frames * 4, out.remaining())
        val outL = abs(out.short.toInt())
        val outR = abs(out.short.toInt())
        assertEquals("Full-right pan must silence left channel", 0, outL)
        assertTrue("Full-right pan must retain right channel signal", outR > 5000)

        val clip = Clip(1L, Uri.parse("content://media/v/1"), 5_000L, 1920, 1080)
        assertTrue(canLosslessTransmux(listOf(clip), emptyList(), emptyList(), Aspect.Original, false, 0))
        assertFalse(canLosslessTransmux(listOf(clip.copy(exposure = 0.2f)), emptyList(), emptyList(), Aspect.Original, false, 0))
        assertFalse(canLosslessTransmux(listOf(clip), emptyList(), emptyList(), Aspect.R9x16, false, 0))

        // Solo/Mute filtering and hidden PiP exclusion in buildComposition
        val hiddenPip = PipClip(10L, Uri.parse("content://media/v/p"), "Hidden", 3_000L, 720, 1280, visible = false)
        val mutedAudio = AudioTrack(20L, Uri.parse("content://media/a/1"), "Muted", muted = true)
        val soloAudio = AudioTrack(21L, Uri.parse("content://media/a/2"), "Solo", solo = true)
        val bgAudio = AudioTrack(22L, Uri.parse("content://media/a/3"), "BG", solo = false)
        val comp = buildComposition(
            ctx = app,
            clips = listOf(clip),
            presentation = Presentation.createForWidthAndHeight(1920, 1080, Presentation.LAYOUT_SCALE_TO_FIT),
            outputWidth = 1920,
            outputHeight = 1080,
            tracks = listOf(mutedAudio, soloAudio, bgAudio),
            pipClips = listOf(hiddenPip)
        )
        // Main sequence + only 1 active solo audio track (bgAudio & mutedAudio excluded)
        assertEquals(2, comp.sequences.size)
        assertFalse(comp.sequences[0].editedMediaItems.first().effects.videoEffects.any { it is androidx.media3.effect.OverlayEffect })
    }

    @Test
    fun proTimelineOperations_markersRippleBatchAttributesLocksAndKeyframeTools() {
        val factory = androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.getInstance(app)
        val vm = factory.create(EditorViewModel::class.java)
        try {
            val c1 = Clip(1L, Uri.parse("content://v/1"), 4_000L, 1920, 1080, exposure = 0.35f, filter = Filter.Cinema)
            val c2 = Clip(2L, Uri.parse("content://v/2"), 4_000L, 1920, 1080)
            val c3 = Clip(3L, Uri.parse("content://v/3"), 4_000L, 1920, 1080)
            vm.clips = listOf(c1, c2, c3)
            vm.selectedId = c1.id

            // Copy & paste color/FX attributes from c1 to multi-selected c2 & c3
            vm.copySelectedAttributes()
            vm.toggleMultiSelectClip(c2.id)
            vm.toggleMultiSelectClip(c3.id)
            vm.pasteAttributesToSelected()
            assertEquals(0.35f, vm.clips[1].exposure, 0.001f)
            assertEquals(Filter.Cinema, vm.clips[2].filter)

            // Batch mute & filter
            vm.batchApplyFilter(Filter.Vivid)
            vm.batchMuteSelected(true)
            assertEquals(Filter.Vivid, vm.clips[1].filter)
            assertTrue(vm.clips[2].muted)
            assertEquals(Filter.Cinema, vm.clips[0].filter)

            // Timeline markers & ripple delete shifting downstream items
            vm.clearMultiSelection()
            vm.addMarkerAtPlayhead("Intro Beat")
            vm.markers = vm.markers + TimelineMarker(99L, 6_000L, "Mid Drop")
            vm.pipClips = listOf(PipClip(50L, Uri.parse("content://v/p"), "Overlay", 2_000L, 720, 1280, offsetMs = 5_000L))
            vm.selectedId = c1.id // 4_000ms at timeline 0
            vm.rippleDeleteSelected(forceRipple = true)
            assertEquals(2, vm.clips.size)
            assertEquals(1_000L, vm.pipClips.first().offsetMs)
            assertEquals(2_000L, vm.markers.first { it.id == 99L }.timeMs)

            // Track locking prevents edits on locked main track
            vm.trackLockedMain = true
            vm.update(c2.id) { it.copy(brightness = 0.9f) }
            assertEquals(0f, vm.clips.first { it.id == c2.id }.brightness, 0.001f)
            vm.trackLockedMain = false

            // Keyframe duplicate, reverse, copy & paste
            vm.selectedId = c2.id
            vm.update(c2.id) {
                it.copy(keyframes = listOf(Keyframe(0.1f, x = -0.5f), Keyframe(0.8f, x = 0.5f)))
            }
            vm.duplicateKeyframe(0)
            assertEquals(3, vm.selected!!.keyframes.size)
            vm.reverseKeyframes()
            assertEquals(0.2f, vm.selected!!.keyframes.first().t, 0.001f)
            vm.copyClipKeyframes()
            vm.selectedId = c3.id
            vm.pasteClipKeyframes()
            assertEquals(3, vm.selected!!.keyframes.size)
        } finally {
            vm.player.release()
            vm.pipPlayer.release()
            vm.audioPreviewPlayer.release()
        }
    }

    @Test
    fun schemaV3RoundTrip_rgbSplitToneVhsMotionBlurTextKeyframesAudioCompressorReverbAndBeatMarkers() {
        assertEquals(3, PROJECT_SCHEMA_VERSION)
        val layer = TextLayer(
            id = 91L,
            text = "NEON TITLE",
            anim = TextAnim.Bounce,
            customFontPath = "/tmp/custom.ttf",
            customFontName = "CustomDisplay.ttf",
            glowEnabled = true,
            keyframes = listOf(
                Keyframe(0f, x = -0.3f, y = 0.2f, scale = 0.8f, opacity = 0.4f),
                Keyframe(1f, x = 0.1f, y = -0.1f, scale = 1.2f, opacity = 1f)
            )
        )
        val clip = Clip(
            id = 90L,
            uri = Uri.parse("content://media/video/90"),
            durationMs = 10_000L,
            width = 1920,
            height = 1080,
            redGain = 1.15f,
            greenGain = 0.95f,
            blueGain = 1.25f,
            shadowTintWarmth = -0.35f,
            highlightTintWarmth = 0.4f,
            vhs = 0.55f,
            motionBlur = 0.45f,
            originalUriBeforeReverse = "content://media/video/orig90",
            transitionType = TransitionType.GlitchCut,
            transitionMs = 450L,
            layers = listOf(layer)
        )
        val restored = clipFromJson(clip.toJson())
        assertEquals(1.15f, restored.redGain, 0.001f)
        assertEquals(0.95f, restored.greenGain, 0.001f)
        assertEquals(1.25f, restored.blueGain, 0.001f)
        assertEquals(-0.35f, restored.shadowTintWarmth, 0.001f)
        assertEquals(0.4f, restored.highlightTintWarmth, 0.001f)
        assertEquals(0.55f, restored.vhs, 0.001f)
        assertEquals(0.45f, restored.motionBlur, 0.001f)
        assertEquals("content://media/video/orig90", restored.originalUriBeforeReverse)
        assertEquals(TransitionType.GlitchCut, restored.transitionType)

        val restoredLayer = restored.layers.first()
        assertEquals(TextAnim.Bounce, restoredLayer.anim)
        assertEquals("/tmp/custom.ttf", restoredLayer.customFontPath)
        assertEquals("CustomDisplay.ttf", restoredLayer.customFontName)
        assertTrue(restoredLayer.glowEnabled)
        assertEquals(2, restoredLayer.keyframes.size)

        val circleClip = clip.copy(transitionType = TransitionType.CircleMask)
        assertEquals(TransitionType.CircleMask, clipFromJson(circleClip.toJson()).transitionType)

        val audio = AudioTrack(
            id = 92L,
            uri = Uri.parse("content://media/audio/92"),
            name = "Mastered.wav",
            compressorAmount = 0.65f,
            reverbAmount = 0.4f
        )
        val restoredAudio = audioFromJson(audio.toJson())
        assertEquals(0.65f, restoredAudio.compressorAmount, 0.001f)
        assertEquals(0.4f, restoredAudio.reverbAmount, 0.001f)

        val beatMarker = TimelineMarker(id = 7L, timeMs = 1500L, label = "Beat 1", color = 0xFF22D3EE.toInt(), isBeat = true)
        assertTrue(beatMarker.isBeat)

        // Shader no-op checks for new v3 GPU uniforms
        assertFalse(CinematicGradeGlEffect(redGain = 1.2f).isNoOp(1920, 1080))
        assertFalse(CinematicGradeGlEffect(shadowTintWarmth = -0.3f).isNoOp(1920, 1080))
        assertFalse(CinematicGradeGlEffect(highlightTintWarmth = 0.25f).isNoOp(1920, 1080))
        assertFalse(CinematicGradeGlEffect(vhs = 0.4f).isNoOp(1920, 1080))
        assertFalse(CinematicGradeGlEffect(motionBlur = 0.3f).isNoOp(1920, 1080))
        assertFalse(canLosslessTransmux(listOf(clip.copy(vhs = 0.3f, transitionType = TransitionType.None, layers = emptyList())), emptyList(), emptyList(), Aspect.Original, false, 0))
    }

    @Test
    fun customPresetStore_savesAndReloadsCustomGradePresets() {
        val dir = File(app.cacheDir, "preset_store_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            val baseClip = Clip(
                id = 1L,
                uri = Uri.parse("content://v/1"),
                durationMs = 4000L,
                width = 1920,
                height = 1080,
                exposure = 0.2f,
                redGain = 0.9f,
                blueGain = 1.2f,
                shadowTintWarmth = -0.4f,
                highlightTintWarmth = 0.35f,
                vhs = 0.25f,
                motionBlur = 0.15f,
                filter = Filter.TealOrange,
                lutName = "Kodak2383"
            )
            val preset = CustomGradePreset(
                id = 501L,
                name = "Teal Neon Look",
                attributes = baseClip.extractAttributes()
            )
            CustomPresetStore.save(dir, listOf(preset))
            val loaded = CustomPresetStore.load(dir)
            assertEquals(1, loaded.size)
            assertEquals("Teal Neon Look", loaded[0].name)
            assertEquals(1.2f, loaded[0].attributes.blueGain, 0.001f)
            assertEquals(-0.4f, loaded[0].attributes.shadowTintWarmth, 0.001f)
            assertEquals(0.25f, loaded[0].attributes.vhs, 0.001f)
            assertEquals(Filter.TealOrange, loaded[0].attributes.filter)
            assertEquals("Kodak2383", loaded[0].attributes.lutName)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun builtInSfxGenerator_synthesizesValidStereoWavForAllPresets() {
        val dir = File(app.cacheDir, "sfx_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            for (sfx in BuiltInSfx.entries) {
                val wav = File(dir, "${sfx.id}.wav")
                BuiltInSfxGenerator.synthesizeToWav(sfx, wav)
                assertTrue("WAV missing for ${sfx.name}", wav.exists())
                val bytes = wav.readBytes()
                assertTrue("WAV too small for ${sfx.name}", bytes.size > 44)
                assertEquals("RIFF", String(bytes, 0, 4))
                assertEquals("WAVE", String(bytes, 8, 4))
                // Verify non-silent audio payload
                var maxAbs = 0
                val bb = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN)
                while (bb.remaining() >= 2) {
                    val v = abs(bb.short.toInt())
                    if (v > maxAbs) maxAbs = v
                }
                assertTrue("Expected audible waveform for ${sfx.name}, got peak $maxAbs", maxAbs > 500)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun beatDetectionAndCompressorReverbDsp_detectBpmAndProcessPcmCleanly() {
        // 120 BPM synthetic peak train: 100ms buckets -> sharp beat every 5 buckets (500ms)
        val peaks = FloatArray(60) { i -> if (i % 5 == 2) 0.92f else 0.12f }
        val result = MediaAnalyzer.detectBeatsFromPeaks(peaks, bucketMs = 100, minBeatSpacingMs = 300L)
        assertTrue("Expected at least 6 detected beats, got ${result.beatsMs.size}", result.beatsMs.size >= 6)
        assertTrue("Expected ~120 BPM, got ${result.bpm}", result.bpm in 110..130)

        val dsp = StudioAudioProcessor(
            totalDurationMs = 1000L,
            compressorAmount = 0.7f,
            reverbAmount = 0.5f
        )
        assertFalse(dsp.isNoOp())
        dsp.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT))
        dsp.flush()

        val frames = 2048
        val input = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val s: Short = if (i < 256) 24000 else 0
            input.putShort(s)
            input.putShort(s)
        }
        input.flip()
        dsp.queueInput(input)
        val out = dsp.output
        assertEquals(frames * 4, out.remaining())
        // After the 256-frame impulse, reverb tail should still produce non-zero samples past frame 1400 (~31ms)
        out.position(1400 * 4)
        var tailPeak = 0
        while (out.remaining() >= 2) {
            val v = abs(out.short.toInt())
            if (v > tailPeak) tailPeak = v
        }
        assertTrue("Expected audible reverb tail > 10, got $tailPeak", tailPeak > 10)
    }

    @Test
    fun pipBlendModesTitlePresetsOfflineAiAndAudioBitrateEstimator() = kotlinx.coroutines.runBlocking {
        val srcBmp = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(180, 120, 60))
        }
        try {
            for (mode in listOf(BlendModeType.Screen, BlendModeType.Add, BlendModeType.Multiply, BlendModeType.Overlay)) {
                val pip = PipClip(1L, Uri.parse("content://v/p"), "Overlay", 3000L, 80, 80, blendMode = mode)
                val rendered = renderStyledPipBitmap(srcBmp, pip, 80, 80)
                assertEquals(80, rendered.width)
                assertEquals(80, rendered.height)
                rendered.recycle()
            }
        } finally {
            srcBmp.recycle()
        }

        // All 5 animated Title Presets + Glow caption rendering
        for (preset in TitlePreset.entries) {
            val layer = buildTitlePresetLayer(id = 1L, preset = preset)
            assertTrue(layer.text.isNotBlank())
            val bmp = CaptionBitmapFactory.render(app, layer.copy(glowEnabled = true))
            assertTrue(bmp.width >= 32 && bmp.height >= 32)
            bmp.recycle()
        }

        // Honest offline AI repository preserves subtitles untouched
        val repo = LocalPlaceholderAiRepository()
        val cues = listOf(SrtCue(1, 0L, 2000L, "Hello world"))
        val (returnedCues, resp) = repo.translateSubtitles(cues, "Spanish")
        assertEquals("Hello world", returnedCues.first().text)
        assertTrue(resp.isPlaceholder)

        // Export size estimator scales with audioBitrateKbps
        val est128 = estimateExportBytes(totalMs = 60_000L, bitrateBps = 8_000_000, audioBitrateKbps = 128)
        val est320 = estimateExportBytes(totalMs = 60_000L, bitrateBps = 8_000_000, audioBitrateKbps = 320)
        assertTrue("320kbps audio should estimate larger file than 128kbps", est320 > est128)
    }

    @Test
    fun viewModelFlagshipWorkflows_customPresetsSlipBeatMarkersTitlePresetsAndTextKeyframes() {
        val factory = androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.getInstance(app)
        val vm = factory.create(EditorViewModel::class.java)
        try {
            val c1 = Clip(
                id = 301L,
                uri = Uri.parse("content://v/301"),
                durationMs = 10_000L,
                width = 1920,
                height = 1080,
                startMs = 2_000L,
                endMs = 6_000L,
                redGain = 1.2f,
                vhs = 0.4f
            )
            val c2 = Clip(id = 302L, uri = Uri.parse("content://v/302"), durationMs = 5_000L, width = 1920, height = 1080)
            vm.clips = listOf(c1, c2)
            vm.selectedId = c1.id

            // Slip edit shifts [startMs, endMs] while preserving output duration
            val beforeDur = vm.selected!!.outputMs
            vm.slipSelectedClip(500L)
            assertEquals(2_500L, vm.selected!!.startMs)
            assertEquals(6_500L, vm.selected!!.endMs)
            assertEquals(beforeDur, vm.selected!!.outputMs)

            // Save custom preset, apply to c2, and delete preset
            val initialPresetCount = vm.customPresets.size
            vm.saveCustomPreset("Retro VHS")
            assertEquals(initialPresetCount + 1, vm.customPresets.size)
            val savedPreset = vm.customPresets.first()
            vm.selectedId = c2.id
            vm.applyCustomPreset(savedPreset)
            assertEquals(1.2f, vm.selected!!.redGain, 0.001f)
            assertEquals(0.4f, vm.selected!!.vhs, 0.001f)
            vm.deleteCustomPreset(savedPreset.id)
            assertEquals(initialPresetCount, vm.customPresets.size)

            // Animated Title Preset + Text Keyframe Motion
            vm.addTitlePreset(TitlePreset.NeonPulse)
            val layer = vm.selected!!.layers.lastOrNull()
            assertNotNull(layer)
            assertTrue(layer!!.glowEnabled)
            vm.addTextKeyframe(layer.id, 0.25f)
            assertEquals(1, vm.selected!!.layers.first { it.id == layer.id }.keyframes.size)
            vm.updateTextKeyframe(layer.id, 0) { it.copy(scale = 1.5f) }
            assertEquals(1.5f, vm.selected!!.layers.first { it.id == layer.id }.keyframes[0].scale, 0.001f)
            vm.deleteTextKeyframe(layer.id, 0)
            assertTrue(vm.selected!!.layers.first { it.id == layer.id }.keyframes.isEmpty())

            // Beat markers clear only beat markers, leaving manual markers intact
            vm.markers = listOf(
                TimelineMarker(1L, 1000L, "Manual", isBeat = false),
                TimelineMarker(2L, 1500L, "Beat 1", isBeat = true),
                TimelineMarker(3L, 2000L, "Beat 2", isBeat = true)
            )
            vm.clearBeatMarkers()
            assertEquals(1, vm.markers.size)
            assertFalse(vm.markers.first().isBeat)

            // 2K 60fps Master export preset sets high quality, bitrate level 3 & 320 kbps audio
            vm.applyPreset(4)
            assertEquals(3, vm.bitrateLevel)
            assertEquals(320, vm.audioBitrateKbps)
            assertTrue(vm.quality >= 720)
        } finally {
            vm.player.release()
            vm.pipPlayer.release()
            vm.audioPreviewPlayer.release()
        }
    }

    @Test
    fun pipExportRegression_constantDimensionsZeroLeakDoubleBufferOverlapFilterAndFallbacks() {
        val fallbackBmp = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(40, 180, 220))
        }
        val recycledBmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { recycle() }
        try {
            // 1. Safe rendering with null or recycled source bitmaps (must never crash)
            val safePip = PipClip(
                id = 501L,
                uri = Uri.parse("content://media/video/pip_safe"),
                label = "SafePiP",
                durationMs = 6_000L,
                width = 1920,
                height = 1080,
                startMs = 0L,
                endMs = 4_000L,
                offsetMs = 2_000L,
                borderWidth = 0.03f,
                cornerRadius = 0.12f,
                shadowEnabled = true,
                chromaKeyEnabled = true,
                blendMode = BlendModeType.Screen
            )
            val target = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
            val scratch = IntArray(320 * 180)
            renderStyledPipBitmapInto(null, safePip, target, scratch)
            renderStyledPipBitmapInto(recycledBmp, safePip, target, scratch)
            renderStyledPipBitmapInto(fallbackBmp, safePip, target, scratch)
            assertEquals(320, target.width)
            assertEquals(180, target.height)
            target.recycle()

            // 2. Long-duration PiP overlay: verify constant bitmap dimensions across before/active/after
            //    and strict double-buffer reuse (at most 2 distinct Bitmap instances across 120 frames)
            val overlay = createPipBitmapOverlay(
                ctx = app,
                pip = safePip,
                effectiveOffsetMs = 2_000L,
                clipTimelineStartMs = 0L,
                outputWidth = 1920,
                outputHeight = 1080,
                fps = 30,
                fallbackBitmap = fallbackBmp
            ) as androidx.media3.effect.BitmapOverlay
            overlay.configure(androidx.media3.common.util.Size(1920, 1080))
            val distinctInstances = LinkedHashSet<Int>()
            var expectedW = -1
            var expectedH = -1
            for (frameIdx in 0 until 120) {
                val tsUs = frameIdx * 100_000L // 0s to 11.9s (spans before 2s, active 2s..6s, after 6s)
                val bmp = overlay.getBitmap(tsUs)
                assertFalse("Returned bitmap must never be recycled", bmp.isRecycled)
                if (expectedW < 0) {
                    expectedW = bmp.width
                    expectedH = bmp.height
                } else {
                    assertEquals("BitmapOverlay width must stay constant across all frames", expectedW, bmp.width)
                    assertEquals("BitmapOverlay height must stay constant across all frames", expectedH, bmp.height)
                }
                distinctInstances += System.identityHashCode(bmp)
                val settings = overlay.getOverlaySettings(tsUs)
                if (tsUs < 2_000_000L || tsUs > 6_000_000L) {
                    assertEquals(0f, settings.alphaScale, 0.001f)
                } else {
                    assertTrue(settings.alphaScale > 0.5f)
                }
            }
            assertTrue(
                "Double-buffered PiP overlay should allocate at most 2 bitmaps across 120 frames, got ${distinctInstances.size}",
                distinctInstances.size <= 2
            )
            overlay.release()

            // 3. Multi-clip + multi-PiP + audio + titles + grading + overlap filtering + repeated builds
            val clip1 = Clip(
                id = 1L, uri = Uri.parse("content://media/video/c1"),
                durationMs = 5_000L, width = 1920, height = 1080,
                exposure = 0.2f, filter = Filter.Cinema,
                layers = listOf(buildTitlePresetLayer(11L, TitlePreset.CinematicIntro))
            )
            val clip2 = Clip(
                id = 2L, uri = Uri.parse("content://media/video/c2"),
                durationMs = 5_000L, width = 1920, height = 1080
            )
            // pipA only overlaps clip1 (0..3s); pipB only overlaps clip2 (6..9s)
            val pipA = safePip.copy(id = 601L, offsetMs = 0L, startMs = 0L, endMs = 3_000L, zIndex = 1)
            val pipB = safePip.copy(id = 602L, offsetMs = 6_000L, startMs = 0L, endMs = 3_000L, zIndex = 2, blendMode = BlendModeType.Overlay)
            val bgm = AudioTrack(701L, Uri.parse("content://media/audio/bgm"), "Music", volume = 0.6f, reverbAmount = 0.3f)
            val pres = Presentation.createForWidthAndHeight(1920, 1080, Presentation.LAYOUT_SCALE_TO_FIT)

            // Repeated composition builds (simulating back-to-back exports without app restart)
            repeat(3) {
                val compNoPip = buildComposition(app, listOf(clip1), pres, 1920, 1080, emptyList(), emptyList())
                assertEquals(1, compNoPip.sequences.size)

                val compMulti = buildComposition(
                    ctx = app,
                    clips = listOf(clip1, clip2),
                    presentation = pres,
                    outputWidth = 1920,
                    outputHeight = 1080,
                    tracks = listOf(bgm),
                    pipClips = listOf(pipA, pipB),
                    fps = 30,
                    pipFallbacks = mapOf(pipA.id to fallbackBmp, pipB.id to fallbackBmp),
                    includePipAudio = false
                )
                // Main video sequence + 1 BGM audio sequence (no extra PiP audio sequences when includePipAudio=false)
                assertEquals(2, compMulti.sequences.size)
                assertEquals(2, compMulti.sequences[0].editedMediaItems.size)
                assertTrue(compMulti.sequences[0].editedMediaItems[0].effects.videoEffects.any { it is androidx.media3.effect.OverlayEffect })
                assertTrue(compMulti.sequences[0].editedMediaItems[1].effects.videoEffects.any { it is androidx.media3.effect.OverlayEffect })
            }

            // Non-overlapping clip must NOT attach PiP OverlayEffect when it has no titles and no overlapping PiPs
            val isolatedEffects = buildVideoEffects(
                ctx = app,
                c = clip2,
                presentation = pres,
                forExport = true,
                fps = 30,
                pipClips = listOf(pipA), // pipA ends at 3000ms
                clipTimelineStartMs = 5_000L, // clip2 starts at 5000ms -> no overlap
                projectTotalMs = 10_000L,
                outputWidth = 1920,
                outputHeight = 1080,
                pipFallbacks = mapOf(pipA.id to fallbackBmp)
            )
            assertFalse(
                "Clip outside PiP window should not allocate an unnecessary OverlayEffect",
                isolatedEffects.any { it is androidx.media3.effect.OverlayEffect }
            )
        } finally {
            fallbackBmp.recycle()
        }
    }

    @Test
    fun phase0_buildSilenceEditedMediaItems_reusesCompactWavForLongOffsets() {
        val fiveMinMs = 300_000L
        val items = buildSilenceEditedMediaItems(app, fiveMinMs)
        // 300,000ms / 2,000ms chunk = 150 compact clipped items sharing one <= 400 KB WAV
        assertEquals(150, items.size)
        val wavFile = File(app.cacheDir, "silence_2000.wav")
        assertTrue("Reusable 2s silent WAV must exist at ${wavFile.absolutePath}", wavFile.exists())
        assertTrue(
            "Reusable 2s silent WAV must stay compact (<= 400 KB), got ${wavFile.length()} bytes",
            wavFile.length() in 100_000L..400_000L
        )
        // Fractional remainder: 2,500ms -> 2 items (2,000ms + 500ms clipped)
        val partial = buildSilenceEditedMediaItems(app, 2_500L)
        assertEquals(2, partial.size)
        assertEquals(500L, partial[1].mediaItem.clippingConfiguration.endPositionMs)
        assertTrue(buildSilenceEditedMediaItems(app, 0L).isEmpty())
    }

    @Test
    fun phase0_waveformDiskCacheAndThumbnailLru_evictAndRoundTrip() {
        val testUri = Uri.parse("content://media/audio/cache_test_${System.nanoTime()}")
        val expected = floatArrayOf(0.05f, 0.25f, 0.72f, 0.99f, 0.41f, 0.12f)
        Waveform.writeCached(app, testUri, expected, bucketMs = 100)
        val restored = Waveform.readCached(app, testUri, bucketMs = 100)
        assertNotNull("Expected cached waveform hit", restored)
        assertEquals(expected.size, restored!!.size)
        for (i in expected.indices) {
            assertEquals(expected[i], restored[i], 0.0001f)
        }

        // MediaThumbnailCache enforces memory cap and evicts oldest entries cleanly
        val cache = MediaThumbnailCache(app, maxMemoryBytes = 2 * 1024 * 1024)
        // Each 512x512 ARGB_8888 bitmap is ~1 MB; inserting 4 must evict the earliest entries
        val bitmaps = (0 until 4).map { Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888) }
        try {
            bitmaps.forEachIndexed { idx, bmp -> cache.put("k$idx", bmp) }
            assertTrue(
                "LRU cache size (${cache.currentSizeBytes}) must stay <= max (${cache.maxSizeBytes})",
                cache.currentSizeBytes <= cache.maxSizeBytes
            )
            assertNull("Oldest bitmap k0 should have been evicted", cache.get("k0"))
            assertNotNull("Newest bitmap k3 should remain resident", cache.get("k3"))
        } finally {
            cache.clearMemory()
            bitmaps.forEach { if (!it.isRecycled) it.recycle() }
        }

        val clock = PlaybackClock()
        clock.update(posMs = 1_250L, projPosMs = 4_500L, playing = true)
        assertEquals(1_250L, clock.positionMs)
        assertEquals(4_500L, clock.projectPositionMs)
        assertTrue(clock.isPlaying)
    }

    @Test
    fun phase0_duplicateClip_generatesFreshUniqueTextLayerIds() {
        val factory = androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.getInstance(app)
        val vm = factory.create(EditorViewModel::class.java)
        try {
            val origLayer = TextLayer(id = 42L, text = "Original Title")
            val clip = Clip(
                id = 10L,
                uri = Uri.parse("content://media/video/dup_src"),
                durationMs = 5_000L,
                width = 1920,
                height = 1080,
                layers = listOf(origLayer)
            )
            vm.clips = listOf(clip)
            vm.selectedId = clip.id
            vm.selectedLayerId = origLayer.id

            vm.duplicate()
            assertEquals(2, vm.clips.size)
            val copy = vm.clips[1]
            assertEquals(1, copy.layers.size)
            assertNotEquals(
                "Duplicated clip must regenerate fresh unique TextLayer IDs",
                origLayer.id,
                copy.layers.first().id
            )

            // Updating the copied clip's text layer must NOT mutate the original clip's layer
            vm.selectedId = copy.id
            vm.updateLayer(copy.layers.first().id) { it.copy(text = "Edited Copy") }
            assertEquals("Original Title", vm.clips[0].layers.first().text)
            assertEquals("Edited Copy", vm.clips[1].layers.first().text)
        } finally {
            vm.player.release()
            vm.pipPlayer.release()
            vm.audioPreviewPlayer.release()
        }
    }

    @Test
    fun phase0_groupedRippleDelete_shiftsDownstreamByFullGroupDuration() {
        val factory = androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.getInstance(app)
        val vm = factory.create(EditorViewModel::class.java)
        try {
            val groupId = 777L
            val c1 = Clip(1L, Uri.parse("content://v/1"), 3_000L, 1920, 1080, groupId = groupId)
            val c2 = Clip(2L, Uri.parse("content://v/2"), 4_000L, 1920, 1080, groupId = groupId)
            val c3 = Clip(3L, Uri.parse("content://v/3"), 5_000L, 1920, 1080)
            vm.clips = listOf(c1, c2, c3)
            vm.selectedId = c1.id // Selecting c1 deletes the entire group (3s + 4s = 7s)
            vm.pipClips = listOf(
                PipClip(10L, Uri.parse("content://v/pip"), "LatePiP", 2_000L, 720, 1280, offsetMs = 9_000L)
            )
            vm.addAudio(Uri.parse("content://a/late"), name = "LateBGM", offsetMs = 8_500L)
            vm.markers = listOf(
                TimelineMarker(30L, 10_000L, "Climax")
            )

            vm.rippleDeleteSelected(forceRipple = true)
            assertEquals(1, vm.clips.size)
            assertEquals(c3.id, vm.clips.first().id)
            // Full 7,000ms removed: 9,000 -> 2,000; 8,500 -> 1,500; 10,000 -> 3,000
            assertEquals(2_000L, vm.pipClips.first().offsetMs)
            assertEquals(1_500L, vm.audioTracks.first().offsetMs)
            assertEquals(3_000L, vm.markers.first().timeMs)
        } finally {
            vm.player.release()
            vm.pipPlayer.release()
            vm.audioPreviewPlayer.release()
        }
    }

    @Test
    fun phase0_cleanupOrphanedGeneratedMedia_deletesUnreferencedAndPreservesReferenced() {
        val vm = EditorViewModel(app)
        val genDir = File(app.filesDir, "generated_media").apply { mkdirs() }
        val legacyProjDir = File(app.filesDir, "projects").apply { mkdirs() }
        val keepFile = File(genDir, "freeze_keep_${System.nanoTime()}.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val orphanGen = File(genDir, "freeze_orphan_${System.nanoTime()}.png").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val orphanLegacy = File(legacyProjDir, "freeze_legacy_${System.nanoTime()}.png").apply { writeBytes(byteArrayOf(7, 8, 9)) }
        try {
            vm.clips = listOf(
                Clip(1L, Uri.fromFile(keepFile), 3_000L, 1920, 1080, isImage = true)
            )
            val removed = vm.cleanupOrphanedGeneratedMedia()
            assertTrue("Expected at least 2 orphaned files cleaned, got $removed", removed >= 2)
            assertTrue("Referenced freeze frame must be preserved", keepFile.exists())
            assertFalse("Unreferenced generated freeze frame must be deleted", orphanGen.exists())
            assertFalse("Legacy unreferenced freeze frame in projectsDir must be deleted", orphanLegacy.exists())
        } finally {
            keepFile.delete()
            orphanGen.delete()
            orphanLegacy.delete()
            vm.player.release()
            vm.pipPlayer.release()
            vm.audioPreviewPlayer.release()
        }
    }

    @Test
    fun phase0_overlayRelease_recyclesCanvasBackgroundAndKaraokeBitmaps() {
        val clip = Clip(1L, Uri.parse("content://v/1"), 4_000L, 1920, 1080)
        val bgOverlay = createCanvasBackgroundOverlay(
            clip,
            1080,
            1920,
            CanvasBackground(CanvasBackgroundMode.Solid, Color.DKGRAY)
        ) as androidx.media3.effect.BitmapOverlay
        val bgBmp = bgOverlay.getBitmap(0L)
        assertFalse(bgBmp.isRecycled)
        bgOverlay.release()
        assertTrue("Canvas background overlay bitmap must be recycled on release()", bgBmp.isRecycled)

        val karaokeLayer = TextLayer(
            id = 88L,
            text = "One Two Three",
            template = CaptionTemplate.KaraokeHighlight,
            words = SrtCodec.buildWordTimings("One Two Three"),
            startFrac = 0f,
            endFrac = 1f
        )
        val karaokeClip = clip.copy(durationMs = 3_000L, startMs = 0L, endMs = 3_000L)
        val textOverlay = createRichTextOverlay(app, karaokeClip, karaokeLayer, forExport = true) as androidx.media3.effect.BitmapOverlay
        val b0 = textOverlay.getBitmap(200_000L)    // Word 0 ("One")
        val b1 = textOverlay.getBitmap(1_500_000L)  // Word 1 ("Two")
        val b2 = textOverlay.getBitmap(2_600_000L)  // Word 2 ("Three") -> b0 should now be recycled!
        assertFalse("Current karaoke bitmap b2 must remain active", b2.isRecycled)
        assertTrue("Superseded karaoke bitmap b0 must be recycled after double-buffer advance", b0.isRecycled)
        textOverlay.release()
        assertTrue("Active karaoke bitmap b2 must be recycled on release()", b2.isRecycled)
        assertTrue("Previous karaoke bitmap b1 must be recycled on release()", b1.isRecycled)
    }

    @Test
    fun phase0_audioBitrateEncoderFactoryAndExpectedAudioCheck() {
        var capturedFormat: Format? = null
        val stubDelegate = object : Codec.EncoderFactory {
            override fun createForAudioEncoding(format: Format): Codec {
                capturedFormat = format
                throw UnsupportedOperationException("Stub delegate invoked cleanly")
            }
            override fun createForVideoEncoding(format: Format): Codec {
                throw UnsupportedOperationException("Video delegate")
            }
        }
        val factory = AudioBitrateEncoderFactory(stubDelegate, audioBitrateBps = 320_000)
        val baseFormat = Format.Builder().setSampleMimeType("audio/mp4a-latm").setAverageBitrate(128_000).build()
        try {
            factory.createForAudioEncoding(baseFormat)
        } catch (_: UnsupportedOperationException) {
            // Expected from stub
        }
        assertNotNull(capturedFormat)
        assertEquals(320_000, capturedFormat!!.averageBitrate)
        assertEquals(320_000, capturedFormat!!.peakBitrate)
        assertTrue(factory.audioNeedsEncoding())

        val photoOnly = listOf(Clip(1L, Uri.parse("content://img/1"), 3_000L, 1080, 1920, isImage = true))
        val mutedTrack = listOf(AudioTrack(1L, Uri.parse("content://a/1"), "Muted", muted = true))
        val activeTrack = listOf(AudioTrack(2L, Uri.parse("content://a/2"), "Music", muted = false))
        assertFalse(hasExpectedExportAudio(app, photoOnly, emptyList(), mutedTrack, includePipAudio = true))
        assertTrue(hasExpectedExportAudio(app, photoOnly, emptyList(), activeTrack, includePipAudio = false))
    }

    @Test
    fun phase1_undoRedoPreservesSelectionAndObsidianFrameUiState() {
        val factory = androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.getInstance(app)
        val vm = factory.create(EditorViewModel::class.java)
        try {
            val layerA = TextLayer(id = 11L, text = "Hello")
            val c1 = Clip(1L, Uri.parse("content://v/1"), 4_000L, 1920, 1080, layers = listOf(layerA))
            val c2 = Clip(2L, Uri.parse("content://v/2"), 4_000L, 1920, 1080)
            val pip1 = PipClip(5L, Uri.parse("content://v/pip"), "Cam", 3_000L, 720, 1280)
            vm.clips = listOf(c1, c2)
            vm.pipClips = listOf(pip1)
            vm.selectedId = c1.id
            vm.selectedPipId = pip1.id
            vm.selectedLayerId = layerA.id

            // Perform an undoable edit while focused on c1 / pip1 / layerA
            vm.update(c1.id) { it.copy(brightness = 0.25f) }
            // Switch selection away to c2 before undoing
            vm.selectedId = c2.id
            vm.selectedPipId = null
            vm.selectedLayerId = null

            vm.undo()
            assertEquals("Undo must restore selected clip ID", c1.id, vm.selectedId)
            assertEquals("Undo must restore selected PiP ID", pip1.id, vm.selectedPipId)
            assertEquals("Undo must restore selected text layer ID", layerA.id, vm.selectedLayerId)
            assertEquals(0f, vm.clips.first().brightness, 0.001f)

            // Verify Obsidian Frame dock categories and 3-detent sheet cycling
            assertEquals(7, DockCategory.entries.size)
            assertEquals(InspectorDetent.Standard, InspectorDetent.Compact.next())
            assertEquals(InspectorDetent.Expanded, InspectorDetent.Standard.next())
            assertEquals(InspectorDetent.Compact, InspectorDetent.Expanded.next())
        } finally {
            vm.player.release()
            vm.pipPlayer.release()
            vm.audioPreviewPlayer.release()
        }
    }

    @Test
    fun phase2_mixedPhotoVideoPlayAll_sequencesPhotosAndVideosWithAccurateCursorAndSeek() {
        val vm = EditorViewModel(app)
        try {
            val photo1 = Clip(1L, Uri.parse("content://media/photo/1"), 60_000L, 1080, 1920, startMs = 0L, endMs = 3_000L, isImage = true)
            val video1 = Clip(2L, Uri.parse("content://media/video/2"), 5_000L, 1920, 1080, startMs = 0L, endMs = 5_000L, isImage = false)
            val photo2 = Clip(3L, Uri.parse("content://media/photo/3"), 60_000L, 1080, 1920, startMs = 0L, endMs = 2_000L, isImage = true)
            vm.clips = listOf(photo1, video1, photo2)
            vm.selectedId = photo1.id

            // playAll() must include BOTH photo and video clips (total = 3s + 5s + 2s = 10s)
            vm.playAll()
            assertTrue("playAll() must enter previewAll mode for mixed photo/video timeline", vm.previewAll)
            assertEquals("playlistTotalMs must include photo durations", 10_000L, vm.playlistTotalMs())
            assertEquals(photo1.id, vm.selectedId)
            assertTrue("Starting playAll() on photo clip must activate photo playback ticker", vm.isPhotoPlaying)

            // Seeking into the middle video clip (4.5s) transitions cleanly from photo -> video
            vm.seekProject(4_500L)
            assertEquals(1, vm.activePlaylistIndex)
            assertEquals(video1.id, vm.selectedId)
            assertFalse("Video clip must not use photo ticker", vm.isPhotoPlaying)

            // Seeking into the trailing photo clip (9.0s -> 1.0s into photo2) transitions cleanly from video -> photo
            vm.seekProject(9_000L)
            assertEquals(2, vm.activePlaylistIndex)
            assertEquals(photo2.id, vm.selectedId)
            assertEquals(1_000L, vm.photoLocalMs)
            assertEquals(9_000L, vm.projectPositionMs())

            // Stop playAll and verify standalone photo scrub, 1-frame step, and togglePlay()
            vm.stopPlayAll()
            assertFalse(vm.previewAll)
            vm.scrubTo(photo1, 1_200L)
            assertEquals(photo1.id, vm.selectedId)
            assertEquals(1_200L, vm.photoLocalMs)
            assertEquals(1_200L, vm.currentProjectCursorMs())

            vm.stepFrame(1)
            assertTrue("1-frame step forward must advance photoLocalMs", vm.photoLocalMs > 1_200L)

            vm.togglePlay()
            assertTrue("Standalone photo togglePlay() must start playback", vm.isPhotoPlaying)
            vm.togglePlay()
            assertFalse("Second togglePlay() must pause photo playback", vm.isPhotoPlaying)
        } finally {
            vm.multiPipController.releaseExtraPlayers()
            vm.multiAudioEngine.releaseExtraPlayers()
            vm.player.release()
            vm.pipPlayer.release()
            vm.audioPreviewPlayer.release()
        }
    }

    @Test
    fun phase2_previewExportParity_photoTransformsMasksChromaAndTransitions() {
        val baseClip = Clip(
            id = 10L,
            uri = Uri.parse("content://media/photo/10"),
            durationMs = 60_000L,
            width = 128,
            height = 128,
            startMs = 0L,
            endMs = 4_000L,
            isImage = true,
            fadeInMs = 500L,
            transitionType = TransitionType.FlashWhite,
            transitionMs = 500L
        )
        // Fade-in & FlashWhite transition evaluation
        val startTr = PlaybackSyncEngine.evaluateTransitionPreview(baseClip, 250L)
        assertEquals(0.5f, startTr.alpha, 0.02f)
        assertEquals(0f, startTr.flashWhiteAlpha, 0.01f)

        val endTr = PlaybackSyncEngine.evaluateTransitionPreview(baseClip, 3_750L)
        assertTrue("FlashWhite transition must ramp white flash alpha > 0.4", endTr.flashWhiteAlpha > 0.4f)

        val slideTr = PlaybackSyncEngine.evaluateTransitionPreview(
            baseClip.copy(transitionType = TransitionType.SlideLeft, transitionMs = 600L),
            3_700L
        )
        assertTrue("SlideLeft transition must shift translationX negative", slideTr.translationXFrac < -0.15f)

        // Combined Ken Burns + Keyframe + Transition transform parity on photos
        val animClip = baseClip.copy(
            anim = Anim.ZoomIn,
            keyframes = listOf(Keyframe(0f, x = 0f, scale = 1f), Keyframe(1f, x = 0.4f, scale = 1.5f)),
            transitionType = TransitionType.None,
            transitionMs = 0L,
            fadeInMs = 0L
        )
        val midXf = PlaybackSyncEngine.evaluatePhotoPreviewTransform(animClip, 2_000L)
        assertTrue("ZoomIn + Keyframe scale at midpoint must exceed 1.3x", midXf.scaleX > 1.3f)
        assertTrue("Keyframe X translation at midpoint must be positive", midXf.translationXFrac > 0.05f)

        // PhotoParityRenderer: crop + filter invert + circle mask + inverted mask + green-screen chroma key
        val greenAndRed = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        for (y in 0 until 80) {
            for (x in 0 until 80) {
                greenAndRed.setPixel(x, y, if (x < 40) Color.rgb(0, 255, 0) else Color.rgb(220, 30, 30))
            }
        }
        try {
            val cropped = PhotoParityRenderer.render(greenAndRed, baseClip.copy(cropL = 0.25f, cropR = 0.25f), bypassGrading = true)
            assertEquals(40, cropped.width)
            cropped.recycle()

            val circleMasked = PhotoParityRenderer.render(
                greenAndRed,
                baseClip.copy(maskShape = MaskShape.Circle, maskFeather = 0.02f),
                bypassGrading = false
            )
            assertTrue("Circle mask center must remain opaque", Color.alpha(circleMasked.getPixel(40, 40)) > 240)
            assertTrue("Circle mask corner must become transparent", Color.alpha(circleMasked.getPixel(2, 2)) < 15)
            circleMasked.recycle()

            val invertedMasked = PhotoParityRenderer.render(
                greenAndRed,
                baseClip.copy(maskShape = MaskShape.Circle, maskFeather = 0.02f, maskInverted = true),
                bypassGrading = false
            )
            assertTrue("Inverted circle mask center must be transparent", Color.alpha(invertedMasked.getPixel(40, 40)) < 15)
            assertTrue("Inverted circle mask corner must be opaque", Color.alpha(invertedMasked.getPixel(2, 2)) > 240)
            invertedMasked.recycle()

            val chromaKeyed = PhotoParityRenderer.render(
                greenAndRed,
                baseClip.copy(chromaKeyEnabled = true, chromaKeyColor = Color.GREEN, chromaKeyTolerance = 0.35f),
                bypassGrading = false
            )
            assertEquals("Pure green pixel must be keyed transparent", 0, Color.alpha(chromaKeyed.getPixel(10, 40)))
            assertEquals("Red subject pixel must remain opaque", 255, Color.alpha(chromaKeyed.getPixel(65, 40)))
            chromaKeyed.recycle()
        } finally {
            greenAndRed.recycle()
        }

        // GPU blendMode parity shader must not be treated as no-op
        assertFalse(CinematicGradeGlEffect(blendMode = BlendModeType.Screen).isNoOp(1920, 1080))
        assertFalse(CinematicGradeGlEffect(blendMode = BlendModeType.Multiply).isNoOp(1920, 1080))

        // Live preview video effects include animations/transitions when liveAnimatePreview = true,
        // while export-only OverlayEffect captions stay out of preview (rendered by GlobalCaptionOverlayHost)
        val vidWithCaption = Clip(
            id = 11L,
            uri = Uri.parse("content://media/video/11"),
            durationMs = 4_000L,
            width = 1920,
            height = 1080,
            anim = Anim.ZoomIn,
            transitionType = TransitionType.SlideLeft,
            transitionMs = 500L,
            layers = listOf(TextLayer(id = 1L, text = "Synced Title"))
        )
        val previewFx = buildVideoEffects(app, vidWithCaption, null, forExport = false, liveAnimatePreview = true)
        val exportFx = buildVideoEffects(app, vidWithCaption, null, forExport = true)
        assertTrue("Live preview must include animated Matrix/Transition effects", previewFx.isNotEmpty())
        assertTrue(
            "Preview must not attach Media3 OverlayEffect captions (handled by GlobalCaptionOverlayHost)",
            previewFx.none { it is androidx.media3.effect.OverlayEffect }
        )
        assertTrue(
            "Export must still attach Media3 OverlayEffect captions",
            exportFx.any { it is androidx.media3.effect.OverlayEffect }
        )
    }

    @Test
    fun phase2_multiPipController_bindsMultipleOverlappingVideoPipsSimultaneously() {
        val vm = EditorViewModel(app)
        try {
            val pip1 = PipClip(101L, Uri.parse("content://media/pip/1"), "Cam A", 6_000L, 720, 1280, offsetMs = 0L, zIndex = 1, chromaKeyEnabled = true)
            val pip2 = PipClip(102L, Uri.parse("content://media/pip/2"), "Cam B", 6_000L, 720, 1280, offsetMs = 500L, zIndex = 3, blendMode = BlendModeType.Screen)
            val pip3 = PipClip(103L, Uri.parse("content://media/pip/3"), "Cam C", 6_000L, 720, 1280, offsetMs = 1_000L, zIndex = 2)
            val pip4Hidden = PipClip(104L, Uri.parse("content://media/pip/4"), "Hidden", 6_000L, 720, 1280, offsetMs = 0L, zIndex = 9, visible = false)
            val pip5Photo = PipClip(105L, Uri.parse("content://media/pip/5"), "Logo", 6_000L, 512, 512, offsetMs = 0L, zIndex = 10, isImage = true)

            vm.pipClips = listOf(pip1, pip2, pip3, pip4Hidden, pip5Photo)
            vm.selectedPipId = pip1.id

            val selected = PlaybackSyncEngine.selectActiveVideoPips(vm.pipClips, timelineMs = 2_000L, selectedPipId = pip1.id)
            assertEquals(listOf(pip1.id, pip2.id, pip3.id), selected.map { it.id })

            vm.syncPipPlayback(timelineMs = 2_000L, mainIsPlaying = false)
            assertEquals(setOf(pip1.id, pip2.id, pip3.id), vm.multiPipController.activeBoundPipIds())

            val p1 = vm.pipPlayerFor(pip1.id)
            val p2 = vm.pipPlayerFor(pip2.id)
            val p3 = vm.pipPlayerFor(pip3.id)
            assertNotNull(p1)
            assertNotNull(p2)
            assertNotNull(p3)
            assertNotSame("Overlapping PiPs 1 & 2 must use distinct ExoPlayer instances", p1, p2)
            assertNotSame("Overlapping PiPs 2 & 3 must use distinct ExoPlayer instances", p2, p3)
            assertNull("Hidden video PiP must not occupy a live player slot", vm.pipPlayerFor(pip4Hidden.id))
            assertNull("Photo PiP must not occupy a video player slot", vm.pipPlayerFor(pip5Photo.id))

            vm.multiPipController.clearAll()
            assertTrue(vm.multiPipController.activeBoundPipIds().isEmpty())
        } finally {
            vm.multiPipController.releaseExtraPlayers()
            vm.multiAudioEngine.releaseExtraPlayers()
            vm.player.release()
            vm.pipPlayer.release()
            vm.audioPreviewPlayer.release()
        }
    }

    @Test
    fun phase2_multiTrackAudioPreviewEngine_mixesMultipleTracksWithFadeAutomationAndDucking() {
        val vm = EditorViewModel(app)
        try {
            val bgm = AudioTrack(
                id = 201L,
                uri = Uri.parse("content://media/audio/bgm"),
                name = "BGM",
                volume = 1.0f,
                offsetMs = 0L,
                durationMs = 10_000L,
                fadeInMs = 1_000L,
                fadeOutMs = 1_000L,
                duckingAmount = 0.6f,
                volumePoints = listOf(VolumePoint(0f, 1f), VolumePoint(0.5f, 0.5f), VolumePoint(1f, 1f))
            )
            val vo = AudioTrack(
                id = 202L,
                uri = Uri.parse("content://media/audio/vo"),
                name = "Voiceover",
                volume = 0.9f,
                offsetMs = 2_000L,
                durationMs = 4_000L,
                isVoiceover = true
            )
            val sfx = AudioTrack(
                id = 203L,
                uri = Uri.parse("content://media/audio/sfx"),
                name = "Whoosh",
                volume = 0.8f,
                offsetMs = 2_500L,
                durationMs = 1_500L
            )
            val muted = AudioTrack(
                id = 204L,
                uri = Uri.parse("content://media/audio/muted"),
                name = "Muted",
                volume = 1.0f,
                offsetMs = 0L,
                durationMs = 10_000L,
                muted = true
            )

            val photoClip = Clip(1L, Uri.parse("content://media/photo/1"), 60_000L, 1080, 1920, startMs = 0L, endMs = 10_000L, isImage = true)
            vm.clips = listOf(photoClip)
            vm.audioTracks = listOf(bgm, vo, sfx, muted)

            // Verify fade-in ramp, automation curve & voiceover ducking math
            val duckWindows = PlaybackSyncEngine.buildDuckWindows(vm.clips, vm.audioTracks, 10_000L)
            assertEquals(1, duckWindows.size)

            val gainAtFadeInMid = PlaybackSyncEngine.evaluateAudioTrackPreviewGain(bgm, 500L, 10_000L, duckWindows)
            assertTrue("Fade-in at 500ms must attenuate gain below 0.55 (got $gainAtFadeInMid)", gainAtFadeInMid in 0.40f..0.55f)

            val gainUnducked = PlaybackSyncEngine.evaluateAudioTrackPreviewGain(bgm, 1_500L, 10_000L, duckWindows)
            val gainDucked = PlaybackSyncEngine.evaluateAudioTrackPreviewGain(bgm, 3_000L, 10_000L, duckWindows)
            assertTrue("BGM under voiceover ducking ($gainDucked) must be significantly quieter than unducked ($gainUnducked)", gainDucked < gainUnducked * 0.5f)

            // Verify simultaneous multi-track binding at 3_000ms (BGM + Voiceover + SFX active; Muted excluded)
            vm.syncAudioPreview(timelineMs = 3_000L, mainIsPlaying = false)
            assertEquals(setOf(bgm.id, vo.id, sfx.id), vm.multiAudioEngine.activeBoundTrackIds())

            // Verify Solo exclusivity
            vm.audioTracks = listOf(bgm, vo.copy(solo = true), sfx, muted)
            vm.syncAudioPreview(timelineMs = 3_000L, mainIsPlaying = false)
            assertEquals(setOf(vo.id), vm.multiAudioEngine.activeBoundTrackIds())
        } finally {
            vm.multiPipController.releaseExtraPlayers()
            vm.multiAudioEngine.releaseExtraPlayers()
            vm.player.release()
            vm.pipPlayer.release()
            vm.audioPreviewPlayer.release()
        }
    }

    @Test
    fun phase2_globalCaptionSync_evaluatesTimingWindowsAnimationsKeyframesAndKaraokeWords() {
        val text = "Hello Studio World"
        val words = SrtCodec.buildWordTimings(text)
        val layer = TextLayer(
            id = 301L,
            text = text,
            x = 0.05f,
            y = -0.6f,
            scale = 1.1f,
            startFrac = 0.2f,
            endFrac = 0.8f,
            anim = TextAnim.Fade,
            template = CaptionTemplate.KaraokeHighlight,
            words = words,
            keyframes = listOf(
                Keyframe(0f, x = -0.2f, y = 0f, scale = 1f, opacity = 1f),
                Keyframe(1f, x = 0.2f, y = 0.1f, scale = 1.2f, opacity = 1f)
            )
        )
        val clipDur = 10_000L // Active window: 2_000ms .. 8_000ms (6_000ms span)

        // Outside timing window -> hidden
        assertFalse(evaluateCaptionState(layer, clipDur, 1_500L).visible)
        assertFalse(evaluateCaptionState(layer, clipDur, 8_500L).visible)

        // Early inside window -> fade-in alpha ramping + first karaoke word active
        val early = evaluateCaptionState(layer, clipDur, 2_150L)
        assertTrue(early.visible)
        assertTrue("Fade anim should ramp alpha < 0.7 near entry (got ${early.alpha})", early.alpha < 0.7f)
        assertEquals(0, early.activeWordIndex)

        // Midpoint inside window -> full alpha, middle karaoke word active, keyframe interpolated
        val mid = evaluateCaptionState(layer, clipDur, 5_000L)
        assertTrue(mid.visible)
        assertEquals(1f, mid.alpha, 0.02f)
        assertEquals(1, mid.activeWordIndex)

        // Late inside window -> final karaoke word active + keyframe offset shifted right
        val late = evaluateCaptionState(layer, clipDur, 7_500L)
        assertTrue(late.visible)
        assertEquals(2, late.activeWordIndex)
        assertTrue("Keyframe X must shift right over clip duration", late.x > early.x)

        // Verify 1:1 parity with export BitmapOverlay.getOverlaySettings() (clip starts at 0us)
        val clip = Clip(1L, Uri.parse("content://media/v/1"), clipDur, 1920, 1080, layers = listOf(layer))
        val exportOverlay = createRichTextOverlay(app, clip, layer, forExport = true) as androidx.media3.effect.BitmapOverlay
        assertEquals(0f, exportOverlay.getOverlaySettings(0L).alphaScale, 0.001f)
        val hiddenSettings = exportOverlay.getOverlaySettings(1_500_000L)
        assertEquals(0f, hiddenSettings.alphaScale, 0.001f)
        val midSettings = exportOverlay.getOverlaySettings(5_000_000L)
        assertEquals(mid.alpha, midSettings.alphaScale, 0.01f)
        assertEquals(mid.x, midSettings.backgroundFrameAnchor.first, 0.01f)
        assertEquals(mid.y, midSettings.backgroundFrameAnchor.second, 0.01f)
        exportOverlay.release()
    }

    @Test
    fun phase2_schemaV3Compatibility_preservedAcrossMixedMediaPipAudioAndCaptions() {
        assertEquals("Schema version must stay 3 in Phase 2", 3, PROJECT_SCHEMA_VERSION)
        val vm = EditorViewModel(app)
        try {
            val photo = Clip(
                id = 1L,
                uri = Uri.parse("content://media/photo/p1"),
                durationMs = 60_000L,
                width = 1080,
                height = 1920,
                startMs = 0L,
                endMs = 3_500L,
                isImage = true,
                anim = Anim.ZoomIn,
                maskShape = MaskShape.Circle,
                transitionType = TransitionType.FlashWhite,
                transitionMs = 400L,
                layers = listOf(
                    TextLayer(
                        id = 10L,
                        text = "Photo Intro",
                        template = CaptionTemplate.KaraokeHighlight,
                        words = SrtCodec.buildWordTimings("Photo Intro")
                    )
                )
            )
            val video = Clip(2L, Uri.parse("content://media/video/v2"), 6_000L, 1920, 1080)
            val pip = PipClip(3L, Uri.parse("content://media/pip/p3"), "Overlay", 4_000L, 720, 1280, chromaKeyEnabled = true, blendMode = BlendModeType.Screen)
            val audio = AudioTrack(4L, Uri.parse("content://media/audio/a4"), "Track", duckingAmount = 0.5f, volumePoints = listOf(VolumePoint(0f, 1f), VolumePoint(1f, 0.5f)))

            vm.clips = listOf(photo, video)
            vm.pipClips = listOf(pip)
            vm.audioTracks = listOf(audio)

            val json = org.json.JSONObject(vm.serializeProjectJson())
            assertEquals(3, json.getInt("schemaVersion"))
            val clipsArr = json.getJSONArray("clips")
            assertEquals(2, clipsArr.length())
            val restoredPhoto = clipFromJson(clipsArr.getJSONObject(0))
            assertTrue(restoredPhoto.isImage)
            assertEquals(MaskShape.Circle, restoredPhoto.maskShape)
            assertEquals(TransitionType.FlashWhite, restoredPhoto.transitionType)
            assertEquals(1, restoredPhoto.layers.size)
            val restoredPip = pipFromJson(json.getJSONArray("pips").getJSONObject(0))
            assertTrue(restoredPip.chromaKeyEnabled)
            assertEquals(BlendModeType.Screen, restoredPip.blendMode)
            val restoredAudio = audioFromJson(json.getJSONArray("audio").getJSONObject(0))
            assertEquals(0.5f, restoredAudio.duckingAmount, 0.001f)
            assertEquals(2, restoredAudio.volumePoints.size)
        } finally {
            vm.multiPipController.releaseExtraPlayers()
            vm.multiAudioEngine.releaseExtraPlayers()
            vm.player.release()
            vm.pipPlayer.release()
            vm.audioPreviewPlayer.release()
        }
    }

    // =========================================================================
    // PHASE 3A REGRESSION TESTS: Professional Keyframe Graph Editor
    // =========================================================================

    @Test
    fun phase3a_keyframeInterpolation_linearEaseInEaseOutEaseInOutAndBezierAccuracy() {
        val linearKfs = listOf(Keyframe(0f, x = 0f, scale = 1f, ease = Ease.Linear), Keyframe(1f, x = 1f, scale = 2f))
        assertEquals(0.25f, KeyframeGraphEngine.evaluateProperty(linearKfs, KeyframeProperty.PosX, 0.25f), 0.0001f)
        assertEquals(1.50f, KeyframeGraphEngine.evaluateProperty(linearKfs, KeyframeProperty.Scale, 0.50f), 0.0001f)

        val easeInKfs = listOf(Keyframe(0f, x = 0f, ease = Ease.EaseIn), Keyframe(1f, x = 1f))
        val easeIn25 = KeyframeGraphEngine.evaluateProperty(easeInKfs, KeyframeProperty.PosX, 0.25f)
        assertEquals(0.0625f, easeIn25, 0.001f)
        assertTrue("EaseIn at t=0.25 must lag behind linear", easeIn25 < 0.25f)

        val easeOutKfs = listOf(Keyframe(0f, x = 0f, ease = Ease.EaseOut), Keyframe(1f, x = 1f))
        val easeOut25 = KeyframeGraphEngine.evaluateProperty(easeOutKfs, KeyframeProperty.PosX, 0.25f)
        assertEquals(0.4375f, easeOut25, 0.001f)
        assertTrue("EaseOut at t=0.25 must lead ahead of linear", easeOut25 > 0.25f)

        val smoothKfs = listOf(Keyframe(0f, rotation = 0f, ease = Ease.Smooth), Keyframe(1f, rotation = 100f))
        assertEquals(0f, KeyframeGraphEngine.evaluateProperty(smoothKfs, KeyframeProperty.Rotation, 0f), 0.001f)
        assertEquals(50f, KeyframeGraphEngine.evaluateProperty(smoothKfs, KeyframeProperty.Rotation, 0.5f), 0.001f)
        assertEquals(100f, KeyframeGraphEngine.evaluateProperty(smoothKfs, KeyframeProperty.Rotation, 1f), 0.001f)
        assertTrue("Ease In-Out at t=0.2 must be slower than linear", KeyframeGraphEngine.evaluateProperty(smoothKfs, KeyframeProperty.Rotation, 0.2f) < 20f)
        assertTrue("Ease In-Out at t=0.8 must be faster than linear", KeyframeGraphEngine.evaluateProperty(smoothKfs, KeyframeProperty.Rotation, 0.8f) > 80f)

        // Cubic Bézier overshoot curve (cy1 = 1.35f) must overshoot past target before settling at 1.0
        val overshoot = BEZIER_CURVE_PRESETS.first { it.id == "overshoot" }
        val bezierKfs = listOf(
            Keyframe(0f, scale = 1f, ease = Ease.Bezier, cx1 = overshoot.cx1, cy1 = overshoot.cy1, cx2 = overshoot.cx2, cy2 = overshoot.cy2),
            Keyframe(1f, scale = 2f)
        )
        val sampled = KeyframeGraphEngine.sampleCurve(bezierKfs, KeyframeProperty.Scale, sampleCount = 64)
        assertTrue("Sampled curve must include start and end points", sampled.first().first == 0f && sampled.last().first == 1f)
        assertEquals(1f, sampled.first().second, 0.001f)
        assertEquals(2f, sampled.last().second, 0.001f)
        assertTrue("Overshoot Bézier curve must exceed target scale=2.0 mid-segment", sampled.any { it.second > 2.02f })
    }

    @Test
    fun phase3a_keyframeGraphOperations_addMoveTimestampDuplicateDeleteReverseAndNavigation() {
        var (list, sel) = KeyframeGraphEngine.upsertAt(emptyList(), 0.2f)
        assertEquals(1, list.size)
        assertEquals(0, sel)
        val r2 = KeyframeGraphEngine.upsertAt(list, 0.8f)
        list = r2.first; sel = r2.second
        assertEquals(2, list.size)
        assertEquals(1, sel)

        // Drag keyframe #1 BEFORE keyframe #0 -> selection index must follow dragged node
        val rEdit = KeyframeGraphEngine.updateAt(list, 1) { it.copy(scale = 2.4f, ease = Ease.EaseIn) }
        list = rEdit.first
        val rDragPast = KeyframeGraphEngine.updateAt(list, 1) { it.copy(t = 0.05f) }
        list = rDragPast.first
        assertEquals("Dragged node moving past neighbor must track to index 0", 0, rDragPast.second)
        assertEquals(2.4f, list[0].scale, 0.001f)
        assertEquals(0.05f, list[0].t, 0.001f)

        // Exact millisecond timestamp move & parser/formatter round-trip
        val durMs = 10_000L
        val rMove = KeyframeGraphEngine.moveTimestampMs(list, 0, targetMs = 4_250L, durationMs = durMs)
        list = rMove.first
        val movedIdx = rMove.second
        assertEquals(1, movedIdx)
        assertEquals(4_250L, KeyframeGraphEngine.fracToTimestampMs(list[movedIdx].t, durMs))
        assertEquals("00:04.250", KeyframeGraphEngine.formatTimestampPrecise(4_250L))
        assertEquals(4_250L, KeyframeGraphEngine.parseTimestampMs("00:04.250"))
        assertEquals(1_250L, KeyframeGraphEngine.parseTimestampMs("1.25s"))
        assertEquals(750L, KeyframeGraphEngine.parseTimestampMs("750ms"))
        assertNull(KeyframeGraphEngine.parseTimestampMs("not_a_time"))

        // Prev / Next navigation from playhead positions
        assertNull(KeyframeGraphEngine.findPreviousIndex(list, 0.1f))
        assertEquals(0, KeyframeGraphEngine.findNextIndex(list, 0.1f))
        assertEquals(0, KeyframeGraphEngine.findPreviousIndex(list, 0.30f))
        assertEquals(1, KeyframeGraphEngine.findNextIndex(list, 0.30f))
        assertEquals(1, KeyframeGraphEngine.findPreviousIndex(list, 0.90f))
        assertNull(KeyframeGraphEngine.findNextIndex(list, 0.90f))

        // Duplicate near 1.0f must shift cleanly without colliding on an existing node
        val rEnd = KeyframeGraphEngine.upsertAt(list, 1.0f)
        val rDup = KeyframeGraphEngine.duplicateAt(rEnd.first, rEnd.second)
        assertEquals(rEnd.first.size + 1, rDup.first.size)
        val dupT = rDup.first[rDup.second].t
        assertTrue("Duplicate of t=1.0 keyframe must shift left below 1.0, got $dupT", dupT < 1.0f)

        // Reverse must invert timestamps AND mirror EaseIn <-> EaseOut + Bézier control points
        val asym = listOf(
            Keyframe(0.1f, x = -0.5f, ease = Ease.EaseIn),
            Keyframe(0.5f, x = 0.2f, ease = Ease.Bezier, cx1 = 0.1f, cy1 = 0.8f, cx2 = 0.4f, cy2 = 0.9f),
            Keyframe(0.9f, x = 0.8f, ease = Ease.Linear)
        )
        val rev = KeyframeGraphEngine.reverseList(asym)
        assertEquals(0.1f, rev[0].t, 0.001f)
        assertEquals(0.8f, rev[0].x, 0.001f)
        assertEquals(Ease.Bezier, rev[0].ease)
        assertEquals(0.6f, rev[0].cx1, 0.001f)
        assertEquals(0.1f, rev[0].cy1, 0.001f)
        assertEquals(Ease.EaseOut, rev[1].ease)
        assertEquals(-0.5f, rev[2].x, 0.001f)

        // Delete clamps next selection safely
        val rDel = KeyframeGraphEngine.deleteAt(rev, 2)
        assertEquals(2, rDel.first.size)
        assertEquals(1, rDel.second)
    }

    @Test
    fun phase3a_viewModelClipPipCaptionKeyframes_playheadSyncSeekingAndPhotoSupport() {
        val vm = EditorViewModel(app)
        try {
            val photoClip = Clip(
                id = 101L,
                uri = Uri.parse("content://media/photo/p101"),
                durationMs = 60_000L,
                width = 1080,
                height = 1920,
                startMs = 0L,
                endMs = 4_000L,
                isImage = true,
                layers = listOf(
                    TextLayer(id = 301L, text = "Hello Graph", startFrac = 0.25f, endFrac = 0.75f)
                )
            )
            val pip = PipClip(
                id = 201L,
                uri = Uri.parse("content://media/pip/p201"),
                label = "Overlay",
                durationMs = 4_000L,
                width = 720,
                height = 720,
                offsetMs = 1_000L,
                startMs = 0L,
                endMs = 2_000L
            )
            vm.clips = listOf(photoClip)
            vm.selectedId = photoClip.id
            vm.pipClips = listOf(pip)
            vm.selectedPipId = pip.id
            vm.selectedLayerId = 301L

            // Photo clip must honor exact playhead fraction when adding keyframes (Phase 3A bugfix)
            vm.seekToClipFrac(photoClip, 0.50f)
            assertEquals(2_000L, vm.playbackClock.positionMs)
            val addedPhotoIdx = vm.upsertClipKeyframe(0.50f)
            assertEquals(0, addedPhotoIdx)
            assertEquals(0.50f, vm.selected!!.keyframes[0].t, 0.001f)

            val dupPhotoIdx = vm.duplicateClipKeyframeTracked(0)
            assertEquals(2, vm.selected!!.keyframes.size)
            assertEquals(1, dupPhotoIdx)
            vm.reverseKeyframes()
            assertEquals(2, vm.selected!!.keyframes.size)

            // PiP keyframes: upsert, tracked update across sort order, seek sync
            val pIdx0 = vm.upsertPipKeyframe(pip.id, 0.2f)
            val pIdx1 = vm.upsertPipKeyframe(pip.id, 0.8f)
            assertEquals(0, pIdx0)
            assertEquals(1, pIdx1)
            val trackedPip = vm.updatePipKeyframeTracked(pip.id, 1) { it.copy(t = 0.05f, scale = 1.6f) }
            assertEquals(0, trackedPip)
            assertEquals(1.6f, vm.selectedPip!!.keyframes[0].scale, 0.001f)

            vm.seekToPipFrac(vm.selectedPip!!, 0.50f)
            assertEquals(2_000L, vm.playbackClock.projectPositionMs)

            // Caption keyframes: upsert, seek within layer window (0.25..0.75 of 4000ms -> 1000..3000ms), copy/clear/paste
            val tIdx = vm.upsertTextKeyframe(301L, 0.0f)
            assertEquals(0, tIdx)
            vm.upsertTextKeyframe(301L, 1.0f)
            vm.updateTextKeyframeTracked(301L, 1) { it.copy(rotation = 45f, opacity = 0.5f) }
            vm.seekToCaptionFrac(vm.selected!!, vm.selected!!.layers.first(), 0.50f)
            assertEquals(2_000L, vm.playbackClock.positionMs)

            vm.copyTextKeyframes(301L)
            vm.clearTextKeyframes(301L)
            assertTrue(vm.selected!!.layers.first().keyframes.isEmpty())
            vm.pasteTextKeyframes(301L)
            assertEquals(2, vm.selected!!.layers.first().keyframes.size)
        } finally {
            vm.multiPipController.releaseExtraPlayers()
            vm.multiAudioEngine.releaseExtraPlayers()
            vm.player.release()
            vm.pipPlayer.release()
            vm.audioPreviewPlayer.release()
        }
    }

    @Test
    fun phase3a_previewAndExportParity_clipPhotoPipAndCaptionKeyframeEvaluation() {
        val kfs = listOf(
            Keyframe(0f, x = -0.4f, y = 0.2f, scale = 0.8f, rotation = -30f, opacity = 0.4f, ease = Ease.Bezier, cx1 = 0.25f, cy1 = 0.1f, cx2 = 0.25f, cy2 = 1f),
            Keyframe(1f, x = 0.4f, y = -0.2f, scale = 1.6f, rotation = 30f, opacity = 1.0f)
        )
        // 1. Video clip: Export matrix at t=0.5 matches paused scrub preview at kfFrac=0.5 AND live preview resuming at liveStartFrac=0.5
        val videoClip = Clip(
            id = 401L,
            uri = Uri.parse("content://media/v/401"),
            durationMs = 8_000L,
            width = 1920,
            height = 1080,
            startMs = 0L,
            endMs = 4_000L,
            speed = 2f,
            keyframes = kfs
        )
        val exportEffects = buildVideoEffects(app, videoClip, presentation = null, forExport = true)
        val scrubEffects = buildVideoEffects(app, videoClip, presentation = null, forExport = false, kfFrac = 0.5f)
        val liveResumeEffects = buildVideoEffects(app, videoClip, presentation = null, forExport = false, kfFrac = -1f, liveAnimatePreview = true, liveStartFrac = 0.5f)

        val exportMat = exportEffects.filterIsInstance<androidx.media3.effect.MatrixTransformation>().first()
        val scrubMat = scrubEffects.filterIsInstance<androidx.media3.effect.MatrixTransformation>().first()
        val liveMat = liveResumeEffects.filterIsInstance<androidx.media3.effect.MatrixTransformation>().first()

        exportMat.getMatrix(0L)
        val mExport = FloatArray(9).also { exportMat.getMatrix(1_000_000L).getValues(it) }
        val mScrub = FloatArray(9).also { scrubMat.getMatrix(0L).getValues(it) }
        val mLiveResume = FloatArray(9).also { liveMat.getMatrix(500_000L).getValues(it) }
        for (i in 0 until 9) {
            assertEquals("Video export vs scrub matrix[$i] mismatch", mExport[i], mScrub[i], 0.002f)
            assertEquals("Video export vs mid-clip live resume matrix[$i] mismatch", mExport[i], mLiveResume[i], 0.002f)
        }

        // 2. Photo clip: Photo preview transform at t=0.5 matches KeyframeGraphEngine.evaluate(kfs, 0.5f)
        val photoClip = videoClip.copy(id = 402L, isImage = true, speed = 1f, startMs = 0L, endMs = 4_000L)
        val expectedKf = KeyframeGraphEngine.evaluate(kfs, 0.5f)
        val photoXf = PlaybackSyncEngine.evaluatePhotoPreviewTransform(photoClip, 2_000L)
        assertEquals(expectedKf.scale, photoXf.scaleX, 0.001f)
        assertEquals(expectedKf.scale, photoXf.scaleY, 0.001f)
        assertEquals(-expectedKf.rotation, photoXf.rotationDeg, 0.01f)
        assertEquals(expectedKf.opacity, photoXf.alpha, 0.001f)

        // 3. PiP layer: PreviewCanvas (evaluatePipTransform) vs Export (evaluatePipOverlaySettings) match 1:1
        val pip = PipClip(
            id = 403L,
            uri = Uri.parse("content://media/p/403"),
            label = "AnimatedPiP",
            durationMs = 4_000L,
            width = 1080,
            height = 1080,
            offsetMs = 1_000L,
            startMs = 0L,
            endMs = 4_000L,
            x = 0.1f,
            y = -0.1f,
            scale = 0.5f,
            rotation = 10f,
            opacity = 0.9f,
            keyframes = kfs
        )
        val previewPip = KeyframeGraphEngine.evaluatePipTransform(pip, timelineMs = 3_000L)
        val exportPip = evaluatePipOverlaySettings(pip, presentationTimeUs = 3_000_000L)
        assertTrue(previewPip.visible)
        assertEquals(previewPip.x, exportPip.backgroundFrameAnchor.first, 0.001f)
        assertEquals(previewPip.y, exportPip.backgroundFrameAnchor.second, 0.001f)
        assertEquals(previewPip.scale, exportPip.scale.first, 0.001f)
        assertEquals(previewPip.rotation, exportPip.rotationDegrees, 0.01f)
        assertEquals(previewPip.opacity, exportPip.alphaScale, 0.001f)

        // 4. Caption layer: preview evaluateCaptionState vs export BitmapOverlay settings parity
        val layer = TextLayer(id = 404L, text = "Graph Parity", startFrac = 0f, endFrac = 1f, keyframes = kfs)
        val capClip = photoClip.copy(layers = listOf(layer))
        val capPreview = evaluateCaptionState(layer, capClip.outputMs, 2_000L)
        val capExportOverlay = createRichTextOverlay(app, capClip, layer, forExport = true) as androidx.media3.effect.BitmapOverlay
        capExportOverlay.getOverlaySettings(0L)
        val capExportSettings = capExportOverlay.getOverlaySettings(2_000_000L)
        assertEquals(capPreview.x, capExportSettings.backgroundFrameAnchor.first, 0.01f)
        assertEquals(capPreview.y, capExportSettings.backgroundFrameAnchor.second, 0.01f)
        assertEquals(capPreview.rotation, capExportSettings.rotationDegrees, 0.05f)
        assertEquals(capPreview.alpha, capExportSettings.alphaScale, 0.01f)
        capExportOverlay.release()
    }

    @Test
    fun phase3a_schemaV3BackwardCompatibility_preservesAllKeyframePropertiesAndBezierHandles() {
        assertEquals("Schema version must remain 3 in Phase 3A", 3, PROJECT_SCHEMA_VERSION)
        val richKfs = listOf(
            Keyframe(0f, x = -0.5f, y = 0.3f, scale = 0.7f, rotation = -45f, opacity = 0.25f, ease = Ease.Bezier, cx1 = 0.34f, cy1 = 1.35f, cx2 = 0.64f, cy2 = 1.0f),
            Keyframe(0.5f, x = 0.0f, y = 0.0f, scale = 1.2f, rotation = 15f, opacity = 0.9f, ease = Ease.Smooth),
            Keyframe(1f, x = 0.6f, y = -0.4f, scale = 1.8f, rotation = 90f, opacity = 1.0f, ease = Ease.EaseOut)
        )
        val clip = Clip(
            id = 501L,
            uri = Uri.parse("content://media/v/501"),
            durationMs = 5_000L,
            width = 1920,
            height = 1080,
            keyframes = richKfs,
            layers = listOf(TextLayer(id = 601L, text = "Title", keyframes = richKfs))
        )
        val pip = PipClip(
            id = 701L,
            uri = Uri.parse("content://media/p/701"),
            label = "PiP",
            durationMs = 3_000L,
            width = 720,
            height = 720,
            keyframes = richKfs
        )

        val restoredClip = clipFromJson(clip.toJson())
        val restoredPip = pipFromJson(pip.toJson())
        assertEquals(3, restoredClip.keyframes.size)
        assertEquals(Ease.Bezier, restoredClip.keyframes[0].ease)
        assertEquals(0.34f, restoredClip.keyframes[0].cx1, 0.0001f)
        assertEquals(1.35f, restoredClip.keyframes[0].cy1, 0.0001f)
        assertEquals(Ease.Smooth, restoredClip.keyframes[1].ease)
        assertEquals(3, restoredClip.layers.first().keyframes.size)
        assertEquals(3, restoredPip.keyframes.size)
        assertEquals(1.35f, restoredPip.keyframes[0].cy1, 0.0001f)
    }

    @Test
    fun pipAudioExport_stereoGainProcessorHandles1To8ChannelsWithoutCrashing() {
        val sampleRates = listOf(44_100, 48_000)
        for (sr in sampleRates) {
            for (ch in 1..8) {
                val proc = StereoGainAudioProcessor(volume = 0.5f, forceStereo = true)
                val outFmt = proc.configure(
                    androidx.media3.common.audio.AudioProcessor.AudioFormat(
                        sr,
                        ch,
                        androidx.media3.common.C.ENCODING_PCM_16BIT
                    )
                )
                assertEquals(sr, outFmt.sampleRate)
                assertEquals(EXPORT_MIX_CHANNELS, outFmt.channelCount)
                proc.flush()

                val frameCount = 64
                val input = java.nio.ByteBuffer
                    .allocateDirect(frameCount * ch * 2)
                    .order(java.nio.ByteOrder.nativeOrder())
                for (f in 0 until frameCount) {
                    for (c in 0 until ch) {
                        input.putShort(16_000)
                    }
                }
                input.flip()
                proc.queueInput(input)
                val out = proc.output
                assertEquals("Output must be 2ch PCM-16 for $ch-ch input", frameCount * 2 * 2, out.remaining())
                val firstL = out.short.toInt()
                val firstR = out.short.toInt()
                assertTrue("Expected non-zero scaled left sample for $ch-ch, got $firstL", firstL > 2_000)
                assertTrue("Expected non-zero scaled right sample for $ch-ch, got $firstR", firstR > 2_000)
            }
        }
    }

    @Test
    fun pipAudioExport_wavResamplingAndPreExtractedPipAudioComposition() {
        // 1. Verify 48 kHz -> 44.1 kHz stereo WAV synthesis with leading silence offset
        val srcRate = 48_000
        val srcFrames = 4_800 // 100 ms at 48 kHz
        val stereoTone = FloatArray(srcFrames * 2) { idx ->
            if (idx % 2 == 0) 0.5f else -0.5f
        }
        val wavFile = File(app.cacheDir, "test_pip_audio_${System.nanoTime()}.wav")
        try {
            writeStereoPcmWav(
                outFile = wavFile,
                leadingSilenceMs = 200L,
                stereoFrames = stereoTone,
                srcFrameCount = srcFrames,
                srcSampleRate = srcRate,
                volume = 0.8f,
                targetSampleRate = EXPORT_MIX_SAMPLE_RATE_HZ
            )
            assertTrue("WAV file must exist", wavFile.exists())
            val bytes = wavFile.readBytes()
            assertTrue("WAV file must contain header + silence + audio", bytes.size > 44 + 35_000)

            val hdr = java.nio.ByteBuffer.wrap(bytes, 0, 44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            assertEquals("RIFF", String(bytes, 0, 4))
            assertEquals("WAVE", String(bytes, 8, 4))
            assertEquals(EXPORT_MIX_CHANNELS.toShort(), hdr.getShort(22))
            assertEquals(EXPORT_MIX_SAMPLE_RATE_HZ, hdr.getInt(24))
            assertEquals(bytes.size - 44, hdr.getInt(40))

            // Leading 200 ms silence region must be zero; audio region after 200 ms must be non-zero
            val silenceBytes = (EXPORT_MIX_SAMPLE_RATE_HZ * 200L / 1000L * 4L).toInt()
            val sampleInSilence = java.nio.ByteBuffer.wrap(bytes, 44 + 400, 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).short
            assertEquals("Leading silence offset must be 0", 0.toShort(), sampleInSilence)
            val sampleInAudioL = java.nio.ByteBuffer.wrap(bytes, 44 + silenceBytes + 400, 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).short.toInt()
            val sampleInAudioR = java.nio.ByteBuffer.wrap(bytes, 44 + silenceBytes + 402, 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).short.toInt()
            assertTrue("Left channel in audio region must be positive (~13107), got $sampleInAudioL", sampleInAudioL in 10_000..16_000)
            assertTrue("Right channel in audio region must be negative (~-13107), got $sampleInAudioR", sampleInAudioR in -16_000..-10_000)

            // 2. Main video + unmuted 1.0x PiP with pre-extracted WAV -> single clean PiP audio item, NO trailing silence
            val mainClip = Clip(1L, Uri.parse("content://media/video/main"), 8_000L, 1920, 1080)
            val pipNormal = PipClip(
                id = 901L,
                uri = Uri.parse("content://media/video/pip_normal"),
                label = "PiP Audio",
                durationMs = 4_000L,
                width = 1080,
                height = 1920,
                startMs = 0L,
                endMs = 4_000L,
                offsetMs = 1_500L,
                volume = 0.8f,
                muted = false,
                speed = 1f
            )
            val pres = Presentation.createForWidthAndHeight(1920, 1080, Presentation.LAYOUT_SCALE_TO_FIT)
            val preMap = mapOf(pipNormal.id to wavFile)

            val compNormal = buildComposition(
                ctx = app,
                clips = listOf(mainClip),
                presentation = pres,
                outputWidth = 1920,
                outputHeight = 1080,
                tracks = emptyList(),
                pipClips = listOf(pipNormal),
                includePipAudio = true,
                preExtractedPipAudio = preMap
            )
            assertEquals("Expected main sequence + 1 PiP audio sequence", 2, compNormal.sequences.size)
            val pipSeqNormal = compNormal.sequences[1]
            assertEquals(
                "1x pre-extracted PiP audio must be 1 uninterrupted WAV item with zero trailing silence",
                1,
                pipSeqNormal.editedMediaItems.size
            )
            assertEquals(Uri.fromFile(wavFile), pipSeqNormal.editedMediaItems[0].mediaItem.localConfiguration?.uri)
            // Main video clip must be normalized with SonicAudioProcessor + StereoGainAudioProcessor for 44.1 kHz stereo mix
            val mainAudioProcs = compNormal.sequences[0].editedMediaItems[0].effects.audioProcessors
            assertTrue(mainAudioProcs.any { it is androidx.media3.common.audio.SonicAudioProcessor })
            assertTrue(mainAudioProcs.any { it is StereoGainAudioProcessor })

            // 3. Main photo clip + sped-up 1.5x PiP with offsetMs > 0 -> prepends silence outside SonicAudioProcessor
            val photoMain = Clip(2L, Uri.parse("content://media/photo/bg"), 6_000L, 1080, 1920, isImage = true)
            val pipFast = pipNormal.copy(id = 902L, offsetMs = 1_000L, speed = 1.5f)
            val preMapFast = mapOf(pipFast.id to wavFile)
            val compPhotoFast = buildComposition(
                ctx = app,
                clips = listOf(photoMain),
                presentation = pres,
                outputWidth = 1080,
                outputHeight = 1920,
                tracks = emptyList(),
                pipClips = listOf(pipFast),
                includePipAudio = true,
                preExtractedPipAudio = preMapFast
            )
            assertEquals("Photo main + unmuted PiP must include PiP audio sequence", 2, compPhotoFast.sequences.size)
            val pipSeqFast = compPhotoFast.sequences[1]
            assertEquals("Sped-up offset PiP must have leading silence item + WAV item", 2, pipSeqFast.editedMediaItems.size)
            assertTrue(
                "Sped-up PiP WAV item must attach SonicAudioProcessor",
                pipSeqFast.editedMediaItems[1].effects.audioProcessors.any { it is androidx.media3.common.audio.SonicAudioProcessor }
            )
            assertTrue(
                "hasExpectedExportAudio must return true when photo main has pre-extracted PiP WAV",
                hasExpectedExportAudio(app, listOf(photoMain), listOf(pipFast), emptyList(), includePipAudio = true, preExtractedPipAudio = preMapFast)
            )

            // 4. Muted PiP must NOT add an audio sequence even if a WAV exists in the map
            val pipMuted = pipNormal.copy(id = 903L, muted = true)
            val compMuted = buildComposition(
                ctx = app,
                clips = listOf(photoMain),
                presentation = pres,
                outputWidth = 1080,
                outputHeight = 1920,
                tracks = emptyList(),
                pipClips = listOf(pipMuted),
                includePipAudio = true,
                preExtractedPipAudio = mapOf(pipMuted.id to wavFile)
            )
            assertEquals("Muted PiP must not create an audio sequence", 1, compMuted.sequences.size)
        } finally {
            wavFile.delete()
        }
    }
}








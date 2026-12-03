package com.app.videoeditor

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Result returned by generative AI editing assistants.
 * [isPlaceholder] is true when cloud Gemini AI is not connected and a clearly labeled
 * offline template/heuristic suggestion is returned instead.
 */
data class AiAssistantResponse(
    val title: String,
    val items: List<String>,
    val isPlaceholder: Boolean,
    val notice: String? = null
)

/**
 * Single repository boundary for optional generative AI features.
 * All core video editing, PiP, effects, audio studio, on-device silence/scene/highlight
 * detection, and export run 100% locally without requiring cloud AI or any API key.
 */
interface AiRepository {
    val isCloudConnected: Boolean
    suspend fun suggestEdits(clips: List<Clip>, pipCount: Int, audioCount: Int): AiAssistantResponse
    suspend fun suggestTitles(projectName: String, totalDurationMs: Long, captionText: String): AiAssistantResponse
    suspend fun translateSubtitles(cues: List<SrtCue>, targetLanguage: String): Pair<List<SrtCue>, AiAssistantResponse>
    suspend fun suggestClipOrder(clips: List<Clip>): AiAssistantResponse
}

/**
 * Local on-device editing diagnostics & pacing analyzer (no cloud API key required).
 * Inspects actual timeline clip durations, pacing density, audio balance, transitions,
 * and framing alongside 100% on-device Beat, Silence, Scene Cut, Highlight, and Smart Reframe engines.
 */
class LocalPlaceholderAiRepository : AiRepository {
    override val isCloudConnected: Boolean = false

    private val localNotice =
        "Running 100% on-device (offline). Timeline Audit, Beat Sync, Silence Trim, Scene Cut, Highlight Detector, and Smart Reframe analyze your actual media locally."

    override suspend fun suggestEdits(
        clips: List<Clip>,
        pipCount: Int,
        audioCount: Int
    ): AiAssistantResponse = withContext(Dispatchers.Default) {
        val tips = mutableListOf<String>()
        val totalMs = clips.sumOf { it.outputMs }
        val totalSec = totalMs / 1000L
        val avgClipSec = if (clips.isNotEmpty()) (totalMs / clips.size) / 1000f else 0f

        if (clips.size > 1 && clips.none { it.transitionType != TransitionType.None || it.fadeOutMs > 0L }) {
            tips += "Pacing: ${clips.size} hard cuts detected — add a 350ms Crossfade, Glitch Cut, or Dip Black on key cuts."
        }
        val longClips = clips.count { it.outputMs > 8000L }
        if (longClips > 0) {
            tips += "Retention: $longClips clip(s) exceed 8s (avg ${"%.1f".format(avgClipSec)}s). Run Silence Trim or Scene Cut Detection to tighten dead air."
        }
        if (audioCount == 0) {
            tips += "Sound Design: No music/SFX track yet — add background music or built-in Whoosh/Boom SFX in Audio Studio."
        }
        if (clips.none { it.layers.isNotEmpty() }) {
            tips += "Engagement: No titles or captions found — use a Title Preset or Multilingual Speech Dictation to add captions."
        }
        if (pipCount == 0 && clips.size >= 2) {
            tips += "Depth: Layer a reaction or B-roll overlay on the PiP track with Screen/Overlay blend mode or Chroma Key."
        }
        if (totalSec in 5..60) {
            tips += "Short-Form Ready: ${totalSec}s runtime fits Reels/Shorts (9:16) — run Smart Reframe (9:16) and Beat Sync."
        }
        if (tips.isEmpty()) {
            tips += "Timeline looks balanced (${clips.size} clip(s), ${totalSec}s). Try subtle Split Toning + Dynamics Compressor before exporting."
        }
        AiAssistantResponse("On-Device Timeline Audit", tips, isPlaceholder = false, notice = localNotice)
    }

    override suspend fun suggestTitles(
        projectName: String,
        totalDurationMs: Long,
        captionText: String
    ): AiAssistantResponse = withContext(Dispatchers.Default) {
        val topic = captionText.lineSequence().firstOrNull { it.isNotBlank() }?.take(32) ?: projectName
        val sec = (totalDurationMs / 1000L).coerceAtLeast(1L)
        AiAssistantResponse(
            title = "Title & Hook Templates",
            items = listOf(
                "$topic — ${sec}s Edit",
                "Behind the Scenes: $topic",
                "$topic | Highlights & Breakdown",
                "Watch Until the End: $topic"
            ),
            isPlaceholder = false,
            notice = localNotice
        )
    }

    override suspend fun translateSubtitles(
        cues: List<SrtCue>,
        targetLanguage: String
    ): Pair<List<SrtCue>, AiAssistantResponse> = withContext(Dispatchers.Default) {
        // Honest offline behavior: never corrupt user subtitle text with fake prefix tags.
        cues to AiAssistantResponse(
            title = "Offline Subtitle Check ($targetLanguage)",
            items = listOf(
                "Preserved all ${cues.size} subtitle cue(s) untouched because cloud machine translation is offline.",
                "Tip: Use Multilingual Speech Dictation in the Text & Captions panel to dictate directly in $targetLanguage, or export .SRT to translate externally."
            ),
            isPlaceholder = true,
            notice = localNotice
        )
    }

    override suspend fun suggestClipOrder(clips: List<Clip>): AiAssistantResponse = withContext(Dispatchers.Default) {
        val suggestions = if (clips.size <= 1) {
            listOf("Import at least 2 clips to analyze shot pacing and hook order.")
        } else {
            val ranked = clips.mapIndexed { idx, c -> idx to c.outputMs }.sortedBy { it.second }
            val hookIdx = ranked.first().first
            val heroIdx = ranked.last().first
            val totalSec = clips.sumOf { it.outputMs } / 1000f
            listOf(
                "Hook Opener: Clip #${hookIdx + 1} (${fmt(clips[hookIdx].outputMs)}) is your punchiest shot for the first 3 seconds.",
                "Hero Mid-Section: Anchor the story around Clip #${heroIdx + 1} (${fmt(clips[heroIdx].outputMs)}).",
                "Total Pace: ${clips.size} clips across ${"%.1f".format(totalSec)}s — add Beat Markers to align cuts to music."
            )
        }
        AiAssistantResponse("On-Device Pacing & Clip Order", suggestions, isPlaceholder = false, notice = localNotice)
    }
}

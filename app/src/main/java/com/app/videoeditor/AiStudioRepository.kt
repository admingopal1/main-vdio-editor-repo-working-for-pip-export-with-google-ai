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
 * Local offline assistant implementation (no cloud services or API key required).
 * Provides clearly labeled local heuristic suggestions alongside 100% on-device
 * silence, scene cut, highlight, and smart vertical reframe analysis.
 */
class LocalPlaceholderAiRepository : AiRepository {
    override val isCloudConnected: Boolean = false

    private val cloudNotice =
        "Running in 100% offline local mode (no API key or cloud account needed). On-device Silence, Scene, Highlight, and Smart Reframe tools process your media directly on your phone."

    override suspend fun suggestEdits(
        clips: List<Clip>,
        pipCount: Int,
        audioCount: Int
    ): AiAssistantResponse = withContext(Dispatchers.Default) {
        val tips = mutableListOf<String>()
        val totalSec = clips.sumOf { it.outputMs } / 1000L
        if (clips.size > 1 && clips.none { it.transitionType != TransitionType.None || it.fadeOutMs > 0L }) {
            tips += "[Sample] Add a 400ms Dip Black or Crossfade transition between your ${clips.size} clips for smoother pacing."
        }
        if (clips.any { it.outputMs > 8000L }) {
            tips += "[Sample] Run On-Device Silence Detection or Scene Cut Detection to tighten clips longer than 8s."
        }
        if (audioCount == 0) {
            tips += "[Sample] Add a background music track in Audio Studio with 45% ducking and 600ms fade-in/out."
        }
        if (pipCount == 0 && clips.size >= 2) {
            tips += "[Sample] Try layering a second angle or reaction video on the PiP track with rounded corners."
        }
        if (totalSec in 5..60) {
            tips += "[Sample] Your ${totalSec}s edit fits vertical Reels/Shorts (9:16) — try Smart Vertical Reframe + Karaoke captions."
        }
        if (tips.isEmpty()) {
            tips += "[Sample] Balance contrast (+0.12), subtle vignette (20%), and a 1080p H.264 High bitrate export."
        }
        AiAssistantResponse("AI Editing Suggestions (Sample)", tips, isPlaceholder = true, notice = cloudNotice)
    }

    override suspend fun suggestTitles(
        projectName: String,
        totalDurationMs: Long,
        captionText: String
    ): AiAssistantResponse = withContext(Dispatchers.Default) {
        val topic = captionText.lineSequence().firstOrNull { it.isNotBlank() }?.take(28) ?: projectName
        val sec = (totalDurationMs / 1000L).coerceAtLeast(1L)
        AiAssistantResponse(
            title = "AI Title Suggestions (Sample)",
            items = listOf(
                "[Sample] $topic — Behind the Scenes (${sec}s Cut)",
                "[Sample] How We Captured $topic in ${sec} Seconds",
                "[Sample] $topic | Cinematic Edit & Highlights",
                "[Sample] Don't Miss This Moment: $topic"
            ),
            isPlaceholder = true,
            notice = cloudNotice
        )
    }

    override suspend fun translateSubtitles(
        cues: List<SrtCue>,
        targetLanguage: String
    ): Pair<List<SrtCue>, AiAssistantResponse> = withContext(Dispatchers.Default) {
        val labeled = cues.map { cue ->
            cue.copy(text = "[$targetLanguage sample] ${cue.text}")
        }
        labeled to AiAssistantResponse(
            title = "Subtitle Translation ($targetLanguage — Sample)",
            items = listOf("Tagged ${labeled.size} subtitle cue(s) as [$targetLanguage sample] in offline mode."),
            isPlaceholder = true,
            notice = cloudNotice
        )
    }

    override suspend fun suggestClipOrder(clips: List<Clip>): AiAssistantResponse = withContext(Dispatchers.Default) {
        val suggestions = if (clips.size <= 1) {
            listOf("[Sample] Import at least 2 clips to receive clip arrangement recommendations.")
        } else {
            val shortestIdx = clips.indices.minByOrNull { clips[it].outputMs } ?: 0
            val longestIdx = clips.indices.maxByOrNull { clips[it].outputMs } ?: clips.lastIndex
            listOf(
                "[Sample] Open with Clip #${shortestIdx + 1} (${fmt(clips[shortestIdx].outputMs)}) as a fast hook.",
                "[Sample] Anchor the middle with Clip #${longestIdx + 1} (${fmt(clips[longestIdx].outputMs)}) as the hero shot.",
                "[Sample] Close on your cleanest wide shot with a 500ms fade-out."
            )
        }
        AiAssistantResponse("AI Clip Arrangement (Sample)", suggestions, isPlaceholder = true, notice = cloudNotice)
    }
}

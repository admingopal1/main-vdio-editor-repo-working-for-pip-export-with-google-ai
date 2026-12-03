package com.app.videoeditor

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * User-saved reusable Color Grading & GPU Effects preset stored in app-private storage.
 */
data class CustomGradePreset(
    val id: Long,
    val name: String,
    val attributes: ClipAttributes,
    val createdAtMs: Long = System.currentTimeMillis()
)

object CustomPresetStore {
    private const val FILE_NAME = "custom_presets_v1.json"

    fun load(dir: File): List<CustomGradePreset> {
        val f = File(dir, FILE_NAME)
        if (!f.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(f.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val a = o.getJSONObject("attrs")
                    add(
                        CustomGradePreset(
                            id = o.getLong("id"),
                            name = o.optString("name", "Preset"),
                            createdAtMs = o.optLong("ts", 0L),
                            attributes = ClipAttributes(
                                brightness = a.optDouble("br", 0.0).toFloat(),
                                contrast = a.optDouble("co", 0.0).toFloat(),
                                saturation = a.optDouble("sa", 0.0).toFloat(),
                                warmth = a.optDouble("wa", 0.0).toFloat(),
                                hue = a.optDouble("hue", 0.0).toFloat(),
                                exposure = a.optDouble("exp", 0.0).toFloat(),
                                whites = a.optDouble("wh", 0.0).toFloat(),
                                blacks = a.optDouble("bl", 0.0).toFloat(),
                                vibrance = a.optDouble("vib", 0.0).toFloat(),
                                tint = a.optDouble("tint", 0.0).toFloat(),
                                gamma = a.optDouble("gam", 1.0).toFloat(),
                                grain = a.optDouble("grain", 0.0).toFloat(),
                                colorFade = a.optDouble("cfade", 0.0).toFloat(),
                                redGain = a.optDouble("rg", 1.0).toFloat(),
                                greenGain = a.optDouble("gg", 1.0).toFloat(),
                                blueGain = a.optDouble("bg", 1.0).toFloat(),
                                shadowTintWarmth = a.optDouble("st", 0.0).toFloat(),
                                highlightTintWarmth = a.optDouble("ht", 0.0).toFloat(),
                                blur = a.optDouble("blur", 0.0).toFloat(),
                                sharpen = a.optDouble("sharp", 0.0).toFloat(),
                                glow = a.optDouble("glow", 0.0).toFloat(),
                                vignette = a.optDouble("vig", 0.0).toFloat(),
                                shadows = a.optDouble("shd", 0.0).toFloat(),
                                highlights = a.optDouble("hl", 0.0).toFloat(),
                                chromaticAberration = a.optDouble("chrom", 0.0).toFloat(),
                                pixelation = a.optDouble("pix", 0.0).toFloat(),
                                glitch = a.optDouble("glt", 0.0).toFloat(),
                                lightLeak = a.optDouble("leak", 0.0).toFloat(),
                                posterize = a.optDouble("post", 0.0).toFloat(),
                                vhs = a.optDouble("vhs", 0.0).toFloat(),
                                motionBlur = a.optDouble("mblur", 0.0).toFloat(),
                                filter = runCatching { Filter.valueOf(a.optString("filter", "None")) }.getOrDefault(Filter.None),
                                lutPath = a.optString("lutPath", "").ifBlank { null },
                                lutName = a.optString("lutName", "").ifBlank { null },
                                lutIntensity = a.optDouble("lutInt", 1.0).toFloat()
                            )
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun save(dir: File, presets: List<CustomGradePreset>) {
        val arr = JSONArray().apply {
            presets.take(40).forEach { p ->
                val a = p.attributes
                put(JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("ts", p.createdAtMs)
                    put("attrs", JSONObject().apply {
                        put("br", a.brightness.toDouble()); put("co", a.contrast.toDouble())
                        put("sa", a.saturation.toDouble()); put("wa", a.warmth.toDouble()); put("hue", a.hue.toDouble())
                        put("exp", a.exposure.toDouble()); put("wh", a.whites.toDouble()); put("bl", a.blacks.toDouble())
                        put("vib", a.vibrance.toDouble()); put("tint", a.tint.toDouble()); put("gam", a.gamma.toDouble())
                        put("grain", a.grain.toDouble()); put("cfade", a.colorFade.toDouble())
                        put("rg", a.redGain.toDouble()); put("gg", a.greenGain.toDouble()); put("bg", a.blueGain.toDouble())
                        put("st", a.shadowTintWarmth.toDouble()); put("ht", a.highlightTintWarmth.toDouble())
                        put("blur", a.blur.toDouble()); put("sharp", a.sharpen.toDouble()); put("glow", a.glow.toDouble())
                        put("vig", a.vignette.toDouble()); put("shd", a.shadows.toDouble()); put("hl", a.highlights.toDouble())
                        put("chrom", a.chromaticAberration.toDouble()); put("pix", a.pixelation.toDouble())
                        put("glt", a.glitch.toDouble()); put("leak", a.lightLeak.toDouble()); put("post", a.posterize.toDouble())
                        put("vhs", a.vhs.toDouble()); put("mblur", a.motionBlur.toDouble())
                        put("filter", a.filter.name)
                        if (a.lutPath != null) put("lutPath", a.lutPath)
                        if (a.lutName != null) put("lutName", a.lutName)
                        put("lutInt", a.lutIntensity.toDouble())
                    })
                })
            }
        }
        runCatching { writeTextAtomic(File(dir, FILE_NAME), arr.toString()) }
    }
}

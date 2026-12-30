package com.tchno.cam

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first

private val Context.dataStore by preferencesDataStore(name = "tchno_presets")

data class Preset(val slot: Int, val name: String, val settings: CameraSettings)

class PresetsRepository(private val context: Context) {

    val names = listOf("C0 · Personal", "C1 · Estrellas", "C2 · Obturador lento", "C3 · Acción", "C4 · Documental")

    private val defaults = listOf(
        CameraSettings(mode = CaptureMode.PRO),
        CameraSettings(mode = CaptureMode.PRO, priority = Priority.M, shutterNs = 15_000_000_000L,
            iso = 1600, focusDiopters = 0f, kelvin = 4000, raw = true),
        CameraSettings(mode = CaptureMode.PRO, priority = Priority.S, shutterNs = 500_000_000L),
        CameraSettings(mode = CaptureMode.PRO, priority = Priority.S, shutterNs = 1_000_000L),
        CameraSettings(mode = CaptureMode.PRO, priority = Priority.A, zoom = 1.5f, ev = -0.33f),
    )

    suspend fun load(slot: Int): Preset {
        val saved = context.dataStore.data.first()[stringPreferencesKey("preset_$slot")]
        return Preset(slot, names[slot], saved?.let { decode(it, defaults[slot]) } ?: defaults[slot])
    }

    suspend fun save(slot: Int, settings: CameraSettings) {
        context.dataStore.edit { it[stringPreferencesKey("preset_$slot")] = encode(settings) }
    }

    private fun encode(s: CameraSettings) = listOf(
        "mode" to s.mode.name, "zoom" to s.zoom, "priority" to s.priority.name, "ev" to s.ev,
        "ss" to s.shutterNs, "iso" to s.iso, "wb" to s.kelvin, "af" to s.focusDiopters,
        "raw" to s.raw, "hi" to s.highRes, "sat" to s.saturation, "con" to s.contrast,
        "sha" to s.sharpness, "int" to s.filterIntensity,
    ).joinToString(";") { "${it.first}=${it.second ?: ""}" }

    private fun decode(text: String, base: CameraSettings): CameraSettings {
        val m = text.split(";").associate { it.substringBefore("=") to it.substringAfter("=") }
        return base.copy(
            mode = CaptureMode.entries.firstOrNull { it.name == m["mode"] } ?: base.mode,
            zoom = m["zoom"]?.toFloatOrNull() ?: base.zoom,
            priority = Priority.entries.firstOrNull { it.name == m["priority"] } ?: base.priority,
            ev = m["ev"]?.toFloatOrNull() ?: base.ev,
            shutterNs = m["ss"]?.toLongOrNull() ?: base.shutterNs,
            iso = m["iso"]?.toIntOrNull() ?: base.iso,
            kelvin = m["wb"]?.toIntOrNull(),
            focusDiopters = m["af"]?.toFloatOrNull(),
            raw = m["raw"].toBoolean(),
            highRes = m["hi"].toBoolean(),
            saturation = m["sat"]?.toIntOrNull() ?: 0,
            contrast = m["con"]?.toIntOrNull() ?: 0,
            sharpness = m["sha"]?.toIntOrNull() ?: 0,
            filterIntensity = m["int"]?.toIntOrNull() ?: 100,
        )
    }
}

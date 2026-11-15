package org.seion.settings

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeionSettingsTest {
    @Test fun `defaults`() {
        val s = SeionSettings.from(emptyPreferences())
        assertNull(s.musicFolders) // computed: internal Music/ + removable volumes
        assertTrue(s.ignoreShortTracks)
        assertEquals(30_000L, s.minDurationMs)
        assertEquals(BackgroundStyle.AMBIENT, s.backgroundStyle)
        assertTrue(s.ambientDrift)
        assertTrue(s.useFolderImages)
        assertTrue(s.onlineCovers)
        assertTrue(s.onlineWifiOnly)
        assertTrue(s.gapless)
        assertFalse(s.shuffle)
        assertEquals(RepeatSetting.OFF, s.repeat)
        assertEquals(SeionSettings(), s)
    }

    @Test fun `stored values are read back`() {
        val p =
            mutablePreferencesOf(
                SeionSettings.Keys.MUSIC_FOLDERS to setOf("/b", "/a"),
                SeionSettings.Keys.IGNORE_SHORT to false,
                SeionSettings.Keys.BACKGROUND to "CLASSIC",
                SeionSettings.Keys.ONLINE to false,
                SeionSettings.Keys.SHUFFLE to true,
                SeionSettings.Keys.REPEAT to 1
            )
        val s = SeionSettings.from(p)
        assertEquals(listOf("/a", "/b"), s.musicFolders)
        assertEquals(0L, s.minDurationMs)
        assertEquals(BackgroundStyle.CLASSIC, s.backgroundStyle)
        assertFalse(s.onlineCovers)
        assertTrue(s.shuffle)
        assertEquals(RepeatSetting.ONE, s.repeat)
    }

    @Test fun `unknown stored values fall back to defaults`() {
        val s = SeionSettings.from(mutablePreferencesOf(SeionSettings.Keys.BACKGROUND to "NEON", SeionSettings.Keys.REPEAT to 42))
        assertEquals(BackgroundStyle.AMBIENT, s.backgroundStyle)
        assertEquals(RepeatSetting.OFF, s.repeat)
    }
}

/** The CrystalX+ switch is OFF by default and persists under "sound_crystalx". */
class SoundSettingsTest {
    @Test fun `CrystalX+ is off by default and read back`() {
        assertFalse(SeionSettings.from(emptyPreferences()).crystalX)
        assertTrue(SeionSettings.from(mutablePreferencesOf(SeionSettings.Keys.CRYSTALX to true)).crystalX)
        assertEquals("sound_crystalx", SeionSettings.Keys.CRYSTALX.name)
    }
}

/** The RenovaPure switch is OFF by default and persists under "sound_renovapure". */
class RenovaPureSettingsTest {
    @Test fun `Seion RenovaPure is off by default and read back`() {
        assertFalse(SeionSettings().renovaPure)
        assertFalse(SeionSettings.from(emptyPreferences()).renovaPure)
        assertTrue(SeionSettings.from(mutablePreferencesOf(SeionSettings.Keys.RENOVA_PURE to true)).renovaPure)
    }

    @Test fun `the RenovaPure switch persists under its own key`() {
        // DataStore keys compare by name: changing it again would silently reset every user's choice.
        val stored = booleanPreferencesKey("sound_renovapure")
        assertTrue(SeionSettings.from(mutablePreferencesOf(stored to true)).renovaPure)
        assertFalse(SeionSettings.from(mutablePreferencesOf(stored to false)).renovaPure)
        assertEquals("sound_renovapure", SeionSettings.Keys.RENOVA_PURE.name)
    }
}

/** The spectrum band is off by default and persists under "now_playing_spectrum". */
class SpectrumSettingsTest {
    @Test fun `spectrum is off by default and read back`() {
        assertFalse(SeionSettings().spectrum)
        assertFalse(SeionSettings.from(emptyPreferences()).spectrum)
        assertTrue(SeionSettings.from(mutablePreferencesOf(SeionSettings.Keys.SPECTRUM to true)).spectrum)
        assertEquals("now_playing_spectrum", SeionSettings.Keys.SPECTRUM.name)
    }
}

/** The Albums grid's order (its "Title ▾" chip) is by title until the user picks another, kept as `album_sort`. */
class AlbumSortSettingTest {
    @Test fun `albums sort by title by default, and the choice is read back`() {
        assertEquals(org.seion.library.AlbumSort.TITLE, SeionSettings.from(emptyPreferences()).albumSort)
        assertEquals(
            org.seion.library.AlbumSort.YEAR,
            SeionSettings.from(mutablePreferencesOf(SeionSettings.Keys.ALBUM_SORT to "YEAR")).albumSort
        )
        assertEquals(
            org.seion.library.AlbumSort.TITLE,
            SeionSettings.from(mutablePreferencesOf(SeionSettings.Keys.ALBUM_SORT to "SIZE")).albumSort
        )
        assertEquals("album_sort", SeionSettings.Keys.ALBUM_SORT.name)
    }

    @Test fun `ReplayGain is off by default, album mode, no pre-amp, and stored values are read and clamped`() {
        val d = SeionSettings.from(emptyPreferences())
        assertFalse(d.replayGain)
        assertTrue(d.replayGainAlbum)
        assertEquals(0, d.replayGainPreampDb)
        assertEquals(org.seion.playback.dsp.ReplayGainMode.OFF, d.replayGainMode)
        val p =
            mutablePreferencesOf(
                SeionSettings.Keys.REPLAY_GAIN to true,
                SeionSettings.Keys.REPLAY_GAIN_MODE to "TRACK",
                SeionSettings.Keys.REPLAY_GAIN_PREAMP to 40
            )
        val s = SeionSettings.from(p)
        assertEquals(org.seion.playback.dsp.ReplayGainMode.TRACK, s.replayGainMode)
        assertEquals(6, s.replayGainPreampDb)
        assertEquals(org.seion.playback.dsp.ReplayGainMode.ALBUM, s.copy(replayGainAlbum = true).replayGainMode)
    }
}

/** The equalizer: off by default; the switch, the preset and both custom slots persist under their own keys. */
class EqSettingsTest {
    private val flat = FloatArray(org.seion.playback.dsp.EqBands.COUNT)

    @Test fun `the equalizer is off by default and the preset is Off`() {
        val d = SeionSettings.from(emptyPreferences())
        assertFalse(d.eqEnabled)
        assertEquals(org.seion.playback.dsp.EqPreset.OFF, d.eqPreset)
        assertNull(d.eqCurve)
        assertEquals(SeionSettings(), SeionSettings.from(emptyPreferences()))
    }

    @Test fun `the switch, the preset and the custom slots are read back`() {
        val s =
            SeionSettings.from(
                mutablePreferencesOf(
                    SeionSettings.Keys.EQ to true,
                    SeionSettings.Keys.EQ_PRESET to "AIRY",
                    SeionSettings.Keys.EQ_CUSTOM1 to "0.5,-1,,2,3.5,4,4,4,4,4",
                    SeionSettings.Keys.EQ_CUSTOM2 to "11,9,9,9,9,9,9,9,9,9,9,9"
                )
            )
        assertEquals(org.seion.playback.dsp.EqPreset.AIRY, s.eqPreset)
        assertEquals(org.seion.playback.dsp.EqParams(org.seion.playback.dsp.EqPreset.AIRY.builtinGains!!), s.eqCurve)
        val c1 = s.eqCustomCurve(org.seion.playback.dsp.EqPreset.CUSTOM1)
        assertEquals(0.5f, c1[0], 0f)
        assertEquals(-1f, c1[1], 0f)
        assertEquals(0f, c1[2], 0f) // an unparsable part reads as 0
        assertEquals(4f, c1[9], 0f)
        // The slot is clamped to ±10 and to ten bands: editing a slot can never produce an out-of-range curve.
        val c2 = s.eqCustomCurve(org.seion.playback.dsp.EqPreset.CUSTOM2)
        assertEquals(10f, c2[0], 0f) // 11 clamps to the range
        assertTrue(c2.drop(1).all { it == 9f })
        assertEquals(10, c2.size)
    }

    @Test fun `the switch off, or the preset Off, means no curve for the engine`() {
        val on = SeionSettings.from(mutablePreferencesOf(SeionSettings.Keys.EQ to true, SeionSettings.Keys.EQ_PRESET to "VOICE"))
        assertNotNull(on.eqCurve)
        assertNull(on.copy(eqEnabled = false).eqCurve)
        assertNull(on.copy(eqPreset = org.seion.playback.dsp.EqPreset.OFF).eqCurve)
    }

    @Test fun `a custom slot's curve is the preset's curve while it is selected`() {
        val s =
            SeionSettings.from(
                mutablePreferencesOf(
                    SeionSettings.Keys.EQ to true,
                    SeionSettings.Keys.EQ_PRESET to "CUSTOM2",
                    SeionSettings.Keys.EQ_CUSTOM2 to "-0.5,-0.5,1,1,1,1,1,1,1,1"
                )
            )
        assertEquals(org.seion.playback.dsp.EqParams(floatArrayOf(-0.5f, -0.5f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f)), s.eqCurve)
        // A never-edited slot is flat, and the engine treats that as no processing.
        assertTrue(SeionSettings.parseEqCustom(null).contentEquals(flat))
        assertEquals("0.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0,0.0", SeionSettings.formatEqCustom(flat))
    }

    @Test fun `unknown stored values fall back to defaults`() {
        val s = SeionSettings.from(mutablePreferencesOf(SeionSettings.Keys.EQ_PRESET to "NEON"))
        assertEquals(org.seion.playback.dsp.EqPreset.OFF, s.eqPreset)
    }

    @Test fun `the equalizer keys are stable`() {
        // DataStore keys compare by name: changing one would silently reset every user's setting.
        assertEquals("sound_eq", SeionSettings.Keys.EQ.name)
        assertEquals("sound_eq_preset", SeionSettings.Keys.EQ_PRESET.name)
        assertEquals("sound_eq_custom1", SeionSettings.Keys.EQ_CUSTOM1.name)
        assertEquals("sound_eq_custom2", SeionSettings.Keys.EQ_CUSTOM2.name)
    }
}

package dev.otolyric

import org.junit.Assert.*
import org.junit.Test

class LyricsTest {
    @Test fun derivesNameFromFinalExtension() {
        assertEquals("夜.live.lrc", lyricFilename("夜.live.mp3"))
        assertEquals("Song.lrc", lyricFilename("Song"))
    }

    @Test fun exportsRepeatedLinesAndLongTracks() {
        val cues = parseLyrics(" Café \r\n\r\nCafé").mapIndexed { i, cue ->
            cue.copy(time = listOf(12359L, 6_001_020L)[i])
        }
        assertEquals("[00:12.35]Café\n[100:01.02]Café\n", renderLyrics(cues))
    }

    @Test fun findsFirstInvalidAtExportPrecision() {
        for (time in listOf(null, 999L, 1009L)) {
            val cues = listOf(Cue("One", 1000), Cue("Two", time))
            assertEquals(1, firstInvalid(cues))
            assertThrows(IllegalArgumentException::class.java) { renderLyrics(cues) }
        }
    }
}

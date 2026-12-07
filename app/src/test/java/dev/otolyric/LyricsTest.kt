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
    @Test fun shiftsEveryTimedLineOrRejectsTheEntireOffset() {
        val cues = listOf(Cue("First", 100), Cue("Skipped"), Cue("Last", 900))
        assertEquals(listOf(Cue("First", 0), Cue("Skipped"), Cue("Last", 800)), shiftLyrics(cues, -100, 1000))
        assertEquals(1000L, shiftLyrics(cues, 100, 1000)?.last()?.time)
        assertNull(shiftLyrics(cues, -101, 1000))
        assertNull(shiftLyrics(cues, 101, 1000))
    }

    @Test fun exportsMetadataAndCentiseconds() {
        val cues = listOf(Cue("Opening", 12349))
        assertEquals("[ti:Midnight Echoes]\n[ar:Unknown Artist]\n[00:12.34]Opening\n",
            renderSong(cues, "Midnight Echoes", "Unknown Artist"))
    }
}

package dev.otolyric

import java.util.Locale

data class Cue(val text: String, val time: Long? = null)

data class LrcImport(
    val cues: List<Cue>,
    val filename: String,
    val offsetMs: Long,
    val ignoredMetadata: Int
)

fun parseLyrics(text: String) = text.lineSequence().map(String::trim)
    .filter(String::isNotEmpty).map(::Cue).toList()

fun lyricFilename(song: String): String {
    val dot = song.lastIndexOf('.')
    return (if (dot > 0) song.substring(0, dot) else song) + ".lrc"
}

fun timestamp(ms: Long): String = String.format(Locale.ROOT, "%02d:%02d.%02d",
    ms / 60_000, ms / 1000 % 60, ms / 10 % 100)

fun firstInvalid(cues: List<Cue>): Int {
    var last = -1L
    for ((index, cue) in cues.withIndex()) {
        val time = cue.time ?: return index
        if (time < 0 || time / 10 <= last) return index
        last = time / 10
    }
    return -1
}

fun renderLyrics(cues: List<Cue>): String {
    require(cues.isNotEmpty() && firstInvalid(cues) == -1)
    return cues.joinToString("\n", postfix = "\n") { "[${timestamp(requireNotNull(it.time))}]${it.text}" }
}

fun parseLrc(content: String, filename: String): LrcImport {
    val timedLine = Regex("^(\\[(\\d{1,3}):(\\d{2})(?:\\.(\\d{1,3}))?])+")
    val timestampTag = Regex("\\[(\\d{1,3}):(\\d{2})(?:\\.(\\d{1,3}))?]")
    val wordTimestamp = Regex("<\\d{1,3}:\\d{2}(?:\\.\\d{1,3})?>")
    val metadata = setOf("ar", "al", "ti", "au", "by", "re", "ve", "la", "length", "id")
    val lines = content.lineSequence().map { it.trim().removePrefix("\uFEFF") }.toList()
    val offsetPattern = Regex("^\\[offset:([+-]?\\d+)]$", RegexOption.IGNORE_CASE)
    val offsetLine = lines.lastOrNull(offsetPattern::matches)
    val offset = offsetLine?.let { line ->
        offsetPattern.matchEntire(line)?.groupValues?.get(1)?.toLongOrNull()
            ?: throw IllegalArgumentException("Invalid LRC offset.")
    } ?: 0L
    var ignoredMetadata = 0
    val parsed = mutableListOf<Pair<Long, Cue>>()

    lines.forEachIndexed { index, line ->
        if (line.isEmpty()) return@forEachIndexed

        if (offsetPattern.matches(line)) return@forEachIndexed

        val metadataTag = Regex("^\\[([a-z]+):.*]$", RegexOption.IGNORE_CASE).matchEntire(line)
        if (metadataTag != null && metadataTag.groupValues[1].lowercase() in metadata) {
            ignoredMetadata++
            return@forEachIndexed
        }
        if (wordTimestamp.containsMatchIn(line)) {
            throw IllegalArgumentException("Word-level timestamps are not supported yet (line ${index + 1}).")
        }

        val match = timedLine.find(line)
            ?: throw IllegalArgumentException("Could not read the timestamp on line ${index + 1}.")
        if (match.range.first != 0) throw IllegalArgumentException("Could not read the timestamp on line ${index + 1}.")
        val lyric = line.substring(match.range.last + 1)
        val tags = timestampTag.findAll(match.value).toList()
        if (tags.isEmpty()) throw IllegalArgumentException("Missing timestamp on line ${index + 1}.")

        for (tag in tags) {
            val minutes = tag.groupValues[1].toLong()
            val seconds = tag.groupValues[2].toLong()
            require(seconds < 60) { "Invalid seconds on line ${index + 1}." }
            val fraction = tag.groupValues[3].padEnd(3, '0').ifEmpty { "000" }.toLong()
            val time = (minutes * 60_000 + seconds * 1000 + fraction + offset)
            require(time >= 0) { "The LRC offset creates a negative timestamp on line ${index + 1}." }
            parsed += time to Cue(lyric, time)
        }
    }

    require(parsed.isNotEmpty()) { "No timed lyric lines were found in this file." }
    val cues = parsed.withIndex().sortedWith(compareBy<IndexedValue<Pair<Long, Cue>>> { it.value.first }
        .thenBy { it.index }).map { it.value.second }
    require(firstInvalid(cues) == -1) { "Some timestamps are too close together for LRC export precision." }
    return LrcImport(cues, filename, offset, ignoredMetadata)
}

fun shiftLyrics(cues: List<Cue>, delta: Long, duration: Long): List<Cue>? = cues.map { cue ->
    val time = cue.time ?: return@map cue
    if (delta < -time || delta > duration - time) return null
    cue.copy(time = time + delta)
}

fun renderSong(cues: List<Cue>, title: String, artist: String): String {
    fun metadata(value: String) = value.replace(Regex("[\\r\\n\\]]+"), " ").trim()
    return "[ti:${metadata(title)}]\n[ar:${metadata(artist)}]\n" + renderLyrics(cues)
}

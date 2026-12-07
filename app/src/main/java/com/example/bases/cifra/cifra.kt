package com.example.bases.cifra

import java.io.File

enum class Kind { CHORD, LYRIC, SECTION, BLANK }
data class CLine(val kind: Kind, val text: String)
data class CifraConfig(val transpose: Int = 0, val font: Int = 18, val offset: Int = 0)

/** Leitura da cifra (letra com acordes em cima, ou formato [C]letra) e transposição de acordes. */
object Cifra {
    private const val ROOT = "[A-G][#b]?"
    private val CHORD = Regex("^$ROOT(?:m|M|maj|min|dim|aug|sus|add|[0-9]|[#b+\\-º°]|\\(|\\)|,)*(?:/$ROOT)?$")
    private val NEUTRAL = Regex("^[|/\\-()x0-9.]+$")
    private val SECTION = Regex(
        "^(\\[[^\\]]+\\]|\\(?(intro|refr[aã]o|estrofe|ponte|solo|final|verso|pr[eé]-?refr[aã]o|coro|interl[uú]dio)[^a-zA-Z]*\\)?:?)$",
        RegexOption.IGNORE_CASE
    )
    private val INLINE = Regex("\\[([^\\]]+)\\]")
    private val SHARP = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    private val FLAT = listOf("C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B")

    fun isChord(tok: String) = CHORD.matches(tok)

    private fun isChordLine(line: String): Boolean {
        val toks = line.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (toks.isEmpty()) return false
        var any = false
        for ((i, t) in toks.withIndex()) {
            when {
                isChord(t) -> any = true
                NEUTRAL.matches(t) -> {}
                i == 0 && t.endsWith(":") && t.length <= 12 -> {}   // "Intro:"
                else -> return false
            }
        }
        return any
    }

    /** Converte "[C]texto [G]mais" em duas linhas: acordes em cima, letra embaixo. */
    private fun fromChordPro(line: String): List<CLine>? {
        val ms = INLINE.findAll(line).toList()
        if (ms.isEmpty() || !ms.all { isChord(it.groupValues[1].trim()) }) return null
        val lyric = StringBuilder()
        val chords = StringBuilder()
        var last = 0
        for (m in ms) {
            lyric.append(line, last, m.range.first)
            while (chords.length < lyric.length) chords.append(' ')
            if (chords.isNotEmpty() && chords.last() != ' ') chords.append(' ')
            chords.append(m.groupValues[1].trim())
            last = m.range.last + 1
        }
        lyric.append(line, last, line.length)
        val out = mutableListOf(CLine(Kind.CHORD, chords.toString().trimEnd()))
        if (lyric.isNotBlank()) out.add(CLine(Kind.LYRIC, lyric.toString()))
        return out
    }

    fun parse(raw: String): List<CLine> {
        val out = mutableListOf<CLine>()
        for (l0 in raw.replace("\r", "").replace("\t", "    ").split("\n")) {
            val l = l0.trimEnd()
            when {
                l.isBlank() -> out.add(CLine(Kind.BLANK, ""))
                else -> {
                    val cp = fromChordPro(l)
                    when {
                        cp != null -> out.addAll(cp)
                        SECTION.matches(l.trim()) -> out.add(CLine(Kind.SECTION, l))
                        isChordLine(l) -> out.add(CLine(Kind.CHORD, l))
                        else -> out.add(CLine(Kind.LYRIC, l))
                    }
                }
            }
        }
        return out
    }

    private fun transposeNote(part: String, n: Int): String {
        val m = Regex("^([A-G][#b]?)(.*)$").find(part) ?: return part
        val root = m.groupValues[1]
        val idx = SHARP.indexOf(root).takeIf { it >= 0 } ?: FLAT.indexOf(root).takeIf { it >= 0 } ?: return part
        val ni = ((idx + n) % 12 + 12) % 12
        val name = if (root.endsWith("b")) FLAT[ni] else SHARP[ni]
        return name + m.groupValues[2]
    }

    fun transposeChord(tok: String, n: Int): String = tok.split("/").joinToString("/") { transposeNote(it, n) }

    private fun transposeLine(line: String, n: Int): String {
        val sb = StringBuilder()
        for (m in Regex("\\S+").findAll(line)) {
            val t = m.value
            val nt = if (isChord(t)) transposeChord(t, n) else t
            while (sb.length < m.range.first) sb.append(' ')
            if (sb.isNotEmpty() && sb.last() != ' ') sb.append(' ')   // mantém espaço entre acordes
            sb.append(nt)
        }
        return sb.toString()
    }

    fun transposed(lines: List<CLine>, n: Int): List<CLine> =
        if (n == 0) lines else lines.map { if (it.kind == Kind.CHORD) it.copy(text = transposeLine(it.text, n)) else it }

    fun loadConfig(f: File): CifraConfig {
        if (!f.exists()) return CifraConfig()
        val map = f.readLines().mapNotNull { l -> l.split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()
        return CifraConfig(
            transpose = map["transpose"]?.toIntOrNull() ?: 0,
            font = map["font"]?.toIntOrNull() ?: 18,
            offset = map["offset"]?.toIntOrNull() ?: 0
        )
    }

    fun saveConfig(f: File, c: CifraConfig) {
        f.writeText("transpose=${c.transpose}\nfont=${c.font}\noffset=${c.offset}\n")
    }
}

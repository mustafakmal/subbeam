package tv.subtitleoverlay

data class Cue(val start: Double, val end: Double, val text: String)

object SrtParser {
    private val timestamp = Regex("^(\\d+):(\\d{2}):(\\d{2})[,.](\\d{1,3})$")
    private val timingLine = Regex("^\\s*(\\d+:\\d{2}:\\d{2}[,.]\\d{1,3})\\s*-->\\s*(\\d+:\\d{2}:\\d{2}[,.]\\d{1,3})(?:\\s+.*)?$")
    private fun seconds(value: String): Double? {
        val m = timestamp.matchEntire(value.trim()) ?: return null
        val fraction = m.groupValues[4].padEnd(3, '0').take(3).toLong() / 1000.0
        return m.groupValues[1].toLong() * 3600 + m.groupValues[2].toLong() * 60 + m.groupValues[3].toLong() + fraction
    }

    fun parse(source: String): List<Cue> {
        val result = mutableListOf<Cue>()
        val body = mutableListOf<String>()
        var start: Double? = null
        var end: Double? = null

        fun flush() {
            val from = start
            val to = end
            val text = body.joinToString("\n")
                .replace(Regex("<[^>]*>"), "")
                .replace(Regex("\\{\\\\an\\d+\\}"), "")
                .trim()
            if (from != null && to != null && to > from && text.isNotEmpty()) result.add(Cue(from, to, text))
            start = null
            end = null
            body.clear()
        }

        val lines = source.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split('\n')
        for (line in lines) {
            val match = timingLine.matchEntire(line)
            if (match != null) {
                flush()
                start = seconds(match.groupValues[1])
                end = seconds(match.groupValues[2])
            } else if (line.isBlank()) {
                flush()
            } else if (start != null) {
                body.add(line)
            }
        }
        flush()
        return result.sortedBy { it.start }
    }
}

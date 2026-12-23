package app.orbit

import java.io.ByteArrayInputStream
import java.util.zip.InflaterInputStream

/**
 * Minimal in-document text extraction for PDF search. Android's
 * PdfRenderer renders pages but exposes no text, so this parses the
 * file directly: objects, FlateDecode streams, ToUnicode CMaps (for
 * subset/Identity-H fonts), the Pages tree order, and text-showing
 * operators with their positions. It is deliberately small — enough
 * to find a term, report its page, and highlight roughly where it is.
 * Files with no text layer (scans) yield no runs and the UI says so.
 */
object PdfText {

    data class Run(
        val page: Int, val text: String,
        val left: Float, val top: Float, val right: Float, val bottom: Float
    )

    private class Obj(val dict: String, val raw: ByteArray?, val flate: Boolean) {
        // Inflate lazily: only content and ToUnicode streams are needed,
        // font/image streams would waste most of the search time.
        private var decoded: ByteArray? = null
        private var tried = false
        fun stream(): ByteArray? {
            if (!tried) {
                tried = true
                decoded = raw?.let { if (flate) inflate(it) else it }
            }
            return decoded
        }
    }

    fun extract(bytes: ByteArray): List<Run> {
        val src = String(bytes, Charsets.ISO_8859_1)
        val objects = HashMap<Int, Obj>()
        val objRe = Regex("""(\d+)\s+\d+\s+obj\b""")
        for (m in objRe.findAll(src)) {
            val num = m.groupValues[1].toInt()
            val end = src.indexOf("endobj", m.range.last)
            if (end < 0) continue
            val bodyStart = m.range.last + 1
            val streamAt = src.indexOf("stream", bodyStart)
            var dict = src.substring(bodyStart, end)
            var stream: ByteArray? = null
            if (streamAt in bodyStart until end) {
                dict = src.substring(bodyStart, streamAt)
                var dataStart = streamAt + 6
                if (src.startsWith("\r\n", dataStart)) dataStart += 2
                else if (dataStart < src.length && (src[dataStart] == '\n' || src[dataStart] == '\r')) dataStart++
                val dataEnd = src.indexOf("endstream", dataStart)
                if (dataEnd > dataStart) {
                    var raw = bytes.copyOfRange(dataStart, dataEnd)
                    while (raw.isNotEmpty() &&
                        (raw.last() == '\n'.code.toByte() || raw.last() == '\r'.code.toByte()))
                        raw = raw.copyOf(raw.size - 1)
                    stream = raw
                }
            }
            objects[num] = Obj(dict, stream, dict.contains("FlateDecode"))
        }

        // ToUnicode CMaps, keyed by the font object that references them.
        val cmaps = HashMap<Int, Map<Int, String>>()
        for ((num, obj) in objects) {
            val ref = Regex("""/ToUnicode\s+(\d+)\s+\d+\s+R""").find(obj.dict) ?: continue
            val cmapObj = objects[ref.groupValues[1].toInt()] ?: continue
            val text = cmapObj.stream()?.let { String(it, Charsets.ISO_8859_1) } ?: continue
            cmaps[num] = parseCMap(text)
        }

        // Page order from the Pages tree.
        val pages = mutableListOf<Pair<Obj, String>>() // page obj to inherited resources
        val catalog = objects.values.firstOrNull { it.dict.contains("/Type") && it.dict.contains("/Catalog") }
        val rootRef = catalog?.let {
            Regex("""/Pages\s+(\d+)\s+\d+\s+R""").find(it.dict)?.groupValues?.get(1)?.toInt()
        }
        fun walk(ref: Int, inheritedRes: String, depth: Int) {
            if (depth > 12) return
            val obj = objects[ref] ?: return
            val res = Regex("""/Resources\s+(\d+)\s+\d+\s+R""").find(obj.dict)
                ?.let { objects[it.groupValues[1].toInt()]?.dict }
                ?: if (obj.dict.contains("/Resources")) obj.dict else inheritedRes
            val kids = Regex("""/Kids\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL)
                .find(obj.dict)?.groupValues?.get(1)
            if (kids != null) {
                for (k in Regex("""(\d+)\s+\d+\s+R""").findAll(kids))
                    walk(k.groupValues[1].toInt(), res, depth + 1)
            } else pages.add(obj to res)
        }
        if (rootRef != null) walk(rootRef, "", 0)
        if (pages.isEmpty()) { // fallback: /Type /Page objects in file order
            for ((_, obj) in objects.toSortedMap())
                if (Regex("""/Type\s*/Page(?![a-zA-Z])""").containsMatchIn(obj.dict))
                    pages.add(obj to obj.dict)
        }

        val runs = mutableListOf<Run>()
        pages.forEachIndexed { pageIndex, (page, res) ->
            val box = Regex("""/MediaBox\s*\[\s*([\d.]+)\s+([\d.]+)\s+([\d.]+)\s+([\d.]+)\s*]""")
                .find(page.dict)?.groupValues
            val pageW = box?.get(3)?.toFloatOrNull() ?: 612f
            val pageH = box?.get(4)?.toFloatOrNull() ?: 792f
            val fonts = HashMap<String, Map<Int, String>?>()
            val fontDict = Regex("""/Font\s*<<(.*?)>>""", RegexOption.DOT_MATCHES_ALL)
                .find(res)?.groupValues?.get(1) ?: res
            for (f in Regex("""/(\w+)\s+(\d+)\s+\d+\s+R""").findAll(fontDict))
                fonts[f.groupValues[1]] = cmaps[f.groupValues[2].toInt()]

            val contentRefs = mutableListOf<Int>()
            Regex("""/Contents\s+(\d+)\s+\d+\s+R""").find(page.dict)
                ?.let { contentRefs.add(it.groupValues[1].toInt()) }
            Regex("""/Contents\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL)
                .find(page.dict)?.groupValues?.get(1)?.let { arr ->
                    for (r in Regex("""(\d+)\s+\d+\s+R""").findAll(arr))
                        contentRefs.add(r.groupValues[1].toInt())
                }
            for (ref in contentRefs) {
                val data = objects[ref]?.stream() ?: continue
                parseContent(String(data, Charsets.ISO_8859_1), fonts,
                    pageIndex, pageW, pageH, runs)
            }
        }
        return runs
    }

    fun inflate(raw: ByteArray): ByteArray? = try {
        InflaterInputStream(ByteArrayInputStream(raw)).readBytes()
    } catch (e: Exception) { null }

    private fun parseCMap(text: String): Map<Int, String> {
        val map = HashMap<Int, String>()
        fun uni(hex: String): String {
            val sb = StringBuilder()
            var i = 0
            while (i + 4 <= hex.length) {
                sb.append(hex.substring(i, i + 4).toInt(16).toChar()); i += 4
            }
            return sb.toString()
        }
        for (m in Regex("""<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>""").findAll(
            text.substringAfter("beginbfchar", "").substringBefore("endbfchar", "")))
            map[m.groupValues[1].toInt(16)] = uni(m.groupValues[2])
        val rangeText = text.substringAfter("beginbfrange", "").substringBefore("endbfrange", "")
        for (m in Regex("""<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>""")
            .findAll(rangeText)) {
            val from = m.groupValues[1].toInt(16)
            val to = m.groupValues[2].toInt(16)
            val base = m.groupValues[3].toInt(16)
            if (to - from in 0..4096)
                for (c in from..to) map[c] = (base + (c - from)).toChar().toString()
        }
        return map
    }

    private class Str(val bytes: ByteArray)

    private fun parseContent(
        content: String, fonts: Map<String, Map<Int, String>?>,
        page: Int, pageW: Float, pageH: Float, out: MutableList<Run>
    ) {
        var font: Map<Int, String>? = null
        var fontKnown = false
        var size = 12f
        var x = 0f; var y = 0f; var lineX = 0f
        var tmScale = 1f
        var ctm = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
        val ctmStack = mutableListOf<FloatArray>()
        fun applyM(m: FloatArray, px: Float, py: Float) =
            floatArrayOf(m[0] * px + m[2] * py + m[4],
                         m[1] * px + m[3] * py + m[5])
        fun concat(m: FloatArray, base: FloatArray): FloatArray {
            val o = applyM(base, m[4], m[5])
            return floatArrayOf(
                m[0] * base[0] + m[1] * base[2],
                m[0] * base[1] + m[1] * base[3],
                m[2] * base[0] + m[3] * base[2],
                m[2] * base[1] + m[3] * base[3],
                o[0], o[1])
        }
        val stack = mutableListOf<Any>()
        fun decode(b: ByteArray): String {
            val cmap = font
            if (fontKnown && cmap != null) {
                val sb = StringBuilder()
                var i = 0
                while (i + 1 < b.size) {
                    val code = ((b[i].toInt() and 0xFF) shl 8) or
                        (b[i + 1].toInt() and 0xFF)
                    sb.append(cmap[code] ?: "")
                    i += 2
                }
                return sb.toString()
            }
            return String(b, Charsets.ISO_8859_1)
        }
        fun show(text: String) {
            if (text.isBlank()) return
            val dev = applyM(ctm, x, y)
            val scaleX = kotlin.math.hypot(ctm[0], ctm[1]) * tmScale
            val scaleY = kotlin.math.hypot(ctm[2], ctm[3]) * tmScale
            val effSize = size * scaleY
            val w = text.length * size * 0.5f * scaleX
            out.add(Run(page, text,
                (dev[0] / pageW).coerceIn(0f, 1f),
                ((pageH - dev[1] - effSize) / pageH).coerceIn(0f, 1f),
                ((dev[0] + w) / pageW).coerceIn(0f, 1f),
                ((pageH - dev[1] + effSize * 0.3f) / pageH).coerceIn(0f, 1f)))
            x += text.length * size * 0.5f
        }
        fun nums(): List<Float> = stack.filterIsInstance<Float>()
        fun operate(tok: String) {
            when (tok) {
                "Tf" -> {
                    val name = stack.filterIsInstance<String>().lastOrNull()
                    fontKnown = name != null && fonts.containsKey(name)
                    font = name?.let { fonts[it] }
                    size = nums().lastOrNull() ?: size
                }
                "Tm" -> {
                    val n = nums()
                    if (n.size >= 6) {
                        x = n[4]; y = n[5]; lineX = x
                        tmScale = kotlin.math.abs(n[0]).takeIf { it > 0f } ?: 1f
                    }
                }
                "cm" -> {
                    val n = nums()
                    if (n.size >= 6) ctm = concat(
                        floatArrayOf(n[0], n[1], n[2], n[3], n[4], n[5]), ctm)
                }
                "q" -> ctmStack.add(ctm.copyOf())
                "Q" -> if (ctmStack.isNotEmpty())
                    ctm = ctmStack.removeAt(ctmStack.size - 1)
                "Td", "TD" -> {
                    val n = nums()
                    if (n.size >= 2) { lineX += n[0]; x = lineX; y += n[1] }
                }
                "T*" -> { x = lineX; y -= size * 1.2f }
                "Tj", "'", "\"" ->
                    (stack.lastOrNull { it is Str } as? Str)?.let {
                        show(decode(it.bytes))
                    }
                "TJ" -> {
                    val sb = StringBuilder()
                    for (item in stack) if (item is Str)
                        sb.append(decode(item.bytes))
                    show(sb.toString())
                }
                "BT" -> { x = 0f; y = 0f; lineX = 0f; tmScale = 1f }
            }
            stack.clear()
        }
        // Manual scanner: regex tokenising was far too slow on-device.
        var i = 0
        val len = content.length
        while (i < len) {
            val c = content[i]
            when {
                c.isWhitespace() -> i++
                c == '<' -> {
                    if (i + 1 < len && content[i + 1] == '<') { i += 2 }
                    else {
                        val end = content.indexOf('>', i)
                        if (end < 0) break
                        val hex = content.substring(i + 1, end)
                            .filter { !it.isWhitespace() }
                        val bytes = ByteArray(hex.length / 2) { k ->
                            hex.substring(k * 2, k * 2 + 2).toInt(16).toByte()
                        }
                        stack.add(Str(bytes))
                        i = end + 1
                    }
                }
                c == '>' -> i += if (i + 1 < len && content[i + 1] == '>') 2 else 1
                c == '(' -> {
                    var depth = 1; var j = i + 1
                    val sb = StringBuilder()
                    while (j < len && depth > 0) {
                        val ch = content[j]
                        if (ch == '\\' && j + 1 < len) {
                            sb.append(content[j + 1]); j += 2
                        } else if (ch == '(') { depth++; sb.append(ch); j++ }
                        else if (ch == ')') {
                            depth--; if (depth > 0) sb.append(ch); j++
                        } else { sb.append(ch); j++ }
                    }
                    stack.add(Str(sb.toString()
                        .toByteArray(Charsets.ISO_8859_1)))
                    i = j
                }
                c == '/' -> {
                    var j = i + 1
                    while (j < len && (content[j].isLetterOrDigit() ||
                            content[j] == '+' || content[j] == '-')) j++
                    stack.add(content.substring(i + 1, j))
                    i = j
                }
                c == '[' || c == ']' -> { stack.add(c.toString()); i++ }
                c.isDigit() || c == '-' || c == '+' || c == '.' -> {
                    var j = i
                    if (content[j] == '-' || content[j] == '+') j++
                    var seenDigit = false
                    while (j < len && (content[j].isDigit() || content[j] == '.')) {
                        if (content[j].isDigit()) seenDigit = true
                        j++
                    }
                    if (seenDigit) {
                        stack.add(content.substring(i, j).toFloatOrNull() ?: 0f)
                        i = j
                    } else i++
                }
                c.isLetter() || c == '\'' || c == '"' || c == '*' -> {
                    var j = i
                    while (j < len && (content[j].isLetter() ||
                            content[j] == '\'' || content[j] == '"' ||
                            content[j] == '*')) j++
                    operate(content.substring(i, j))
                    i = j
                }
                else -> i++
            }
        }
    }
}

package top.dsh.splayerremote.domain

import top.dsh.splayerremote.data.LyricLine

/**
 * 找出某一时刻应该高亮哪一行。
 *
 * 返回满足 `startTime <= positionMs` 的最后一行下标；没有则 -1。
 * 歌词按 startTime 升序，用二分而非线性扫描——高频轮询时也不构成瓶颈。
 */
fun lyricIndexAt(lines: List<LyricLine>, positionMs: Long): Int {
    if (lines.isEmpty()) return -1
    var low = 0
    var high = lines.size - 1
    var result = -1
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (lines[mid].startTime <= positionMs) {
            result = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    return result
}

/** 一行里的一段文字及其已亮比例 */
data class LyricSpan(val text: String, val progress: Float)

/** 保留逐行歌词的原有节奏：在行时长的 85% 处扫完，末尾留白；不是字级时间。 */
const val SCAN_LEAD_RATIO = 0.85f

// 扩展字素簇：一个表情可能包含代理对、肤色、ZWJ 等多个 UTF-16 单元。
private val grapheme = Regex("\\X")

internal data class SweepSegment(
    val start: Int,
    val endExclusive: Int,
    val startMs: Double,
    val endMs: Double,
) {
    fun progress(positionMs: Long): Float = when {
        positionMs <= startMs -> 0f
        positionMs >= endMs -> 1f
        else -> ((positionMs - startMs) / (endMs - startMs)).toFloat()
    }
}

internal data class LyricSweep(val text: String, val segments: List<SweepSegment>)

/**
 * 只在换行时准备文字和时间段，绘制帧只需查询 progress。区间偏移与 Compose
 * 文本布局一样使用 UTF-16。来源未知时，不能把普通 LRC 的单个 word 当成真逐字。
 */
internal fun lyricSweep(
    line: LyricLine,
    wordTimed: Boolean? = null,
    nextStartMs: Long? = null,
): LyricSweep {
    val raw = line.text
    val text = raw.ifBlank { "·" }
    val ranges = grapheme.findAll(text).map { it.range }.toList()
    val words = line.words.filter { it.word.isNotEmpty() }
    val first = words.firstOrNull()
    val hasTiming = wordTimed ?: (first != null && words.any {
        it.startTime != first.startTime || it.endTime != first.endTime
    })
    if (hasTiming && raw.isNotBlank() && words.all { it.endTime > it.startTime }) {
        var offset = 0
        val segments = words.map { word ->
            val start = offset
            offset += word.word.length
            SweepSegment(start, offset, word.startTime.toDouble(), word.endTime.toDouble())
        }
        // 源数据若把一个字素拆成几个 word，退回整行扫描，避免撕裂表情。
        if (segments.all { segment -> ranges.binarySearchBy(segment.start) { it.first } >= 0 }) {
            return LyricSweep(text, segments)
        }
    }

    // 部分 LRC 没有结束时间。优先用下一行起点；末行无法推断时给一次短扫过。
    val start = line.startTime.toDouble()
    val end = listOfNotNull(line.endTime, nextStartMs)
        .filter { it > line.startTime }.minOrNull()?.toDouble() ?: (start + 4_000.0)
    val step = (end - start) * SCAN_LEAD_RATIO / ranges.size
    return LyricSweep(text, ranges.mapIndexed { i, range ->
        SweepSegment(range.first, range.last + 1, start + step * i, start + step * (i + 1))
    })
}

/** 不依赖排版的文字/进度快照，供非绘制场景和单元测试使用。 */
fun highlightSpans(
    line: LyricLine,
    positionMs: Long,
    wordTimed: Boolean? = null,
    nextStartMs: Long? = null,
): List<LyricSpan> {
    val sweep = lyricSweep(line, wordTimed, nextStartMs)
    return sweep.segments.map {
        LyricSpan(sweep.text.substring(it.start, it.endExclusive), it.progress(positionMs))
    }
}

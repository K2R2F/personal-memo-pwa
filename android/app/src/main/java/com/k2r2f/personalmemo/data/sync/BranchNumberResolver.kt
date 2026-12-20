package com.k2r2f.personalmemo.data.sync

import java.security.SecureRandom

object BranchNumberResolver {

    private val random = SecureRandom()
    private val chars = "0123456789abcdefghijklmnopqrstuvwxyz"

    /**
     * 作成日時（ミリ秒36進数）＋ ランダム英数字でオフラインでも絶対一意の memo_id を生成。
     * Web PWA (docs/app.js) と同じプレフィックス形式。
     */
    fun generateMemoId(nowMillis: Long = System.currentTimeMillis()): String {
        val timePart = nowMillis.toString(36)
        val randPart = buildString(6) {
            repeat(6) {
                append(chars[random.nextInt(chars.length)])
            }
        }
        return "memo_${timePart}_$randPart"
    }

    /**
     * 通常新規作成時の次番号（既存の単純整数番号の最大値 + 1）。
     * 枝番（"5-1" 等）とは混ぜずに採番し、万一使用済みなら空き番号まで進める。
     */
    fun allocateNextSimpleNo(usedNos: Set<String>): String {
        val maxInt = usedNos
            .asSequence()
            .filter { it.matches(Regex("^\\d+$")) }
            .mapNotNull { it.toIntOrNull() }
            .maxOrNull() ?: 0
        var candidate = maxInt + 1
        while (usedNos.contains(candidate.toString())) {
            candidate += 1
        }
        return candidate.toString()
    }

    /**
     * フラット枝番採番：
     * - "5" が使用済み -> "5-1"、"5-1" も使用済み -> "5-2" ...
     * - 既に枝番（"5-1"）が再競合した場合もルート "5" を基準に "5-2", "5-3"... を採番し、
     *   "5-1-1" のような無限ネストを防ぐ。
     */
    fun allocateBranchNo(baseNo: String, usedNos: Set<String>): String {
        val cleanBase = baseNo.trim().ifEmpty { "1" }
        val rootNo = cleanBase.substringBefore("-").ifEmpty { cleanBase }
        var suffix = 1
        while (usedNos.contains("$rootNo-$suffix")) {
            suffix += 1
        }
        return "$rootNo-$suffix"
    }

    /**
     * 競合していた元の番号を本文末尾に1行追記する（重複追記を防止）。
     */
    fun appendConflictOriginNote(content: String, originalNo: String): String {
        val noteLine = "※競合元番号: $originalNo"
        if (content.contains(noteLine)) return content
        return if (content.isBlank()) noteLine else "$content\n$noteLine"
    }
}

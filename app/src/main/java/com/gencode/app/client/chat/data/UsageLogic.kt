package com.gencode.app.client.chat.data

import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.SessionUsage

/** Üst çubuktaki kullanım satırı: bağlamda kaç token var, pencerenin yüzde kaçı boş, toplam maliyet. */
data class UsageLine(
    val contextTokens: Long,
    /** true: sunucudan ölçülmüş; false: metin uzunluğundan tahmin. */
    val measured: Boolean,
    val remainingPercent: Int,
    val cost: Double?,
)

/** Kullanım bilgisinin SAF mantığı (Android'e bağımlı değil). */
object UsageLogic {

    /** Canlı `session.usage` olaylarıyla maliyet / token'ları güncel tutar (bağlam ölçümü ayrıca okunur). */
    fun reduce(current: Map<String, SessionUsage>, events: List<GenCodeEvent>): Map<String, SessionUsage> {
        var out = current
        for (e in events) {
            if (e !is GenCodeEvent.UsageUpdated) continue
            val old = out[e.sessionId] ?: SessionUsage(e.sessionId)
            out = out + (e.sessionId to old.copy(cost = e.cost ?: old.cost, tokens = e.tokens ?: old.tokens))
        }
        return out
    }

    /**
     * Ölçüm varsa onu, yoksa [estimatedTokens] tahminini [fallbackWindow] pencereye göre kullanır.
     */
    fun line(usage: SessionUsage?, estimatedTokens: Int, fallbackWindow: Int): UsageLine {
        val measured = usage?.contextTokens
        val limit = usage?.contextLimit ?: fallbackWindow.toLong()
        val used = measured ?: estimatedTokens.toLong()
        val remaining = if (limit <= 0) 100 else (100 - used * 100 / limit).toInt().coerceIn(0, 100)
        return UsageLine(used, measured != null, remaining, usage?.cost)
    }
}

package com.gencode.app.client.team.data

import com.gencode.app.core.api.AvailableModel
import com.gencode.app.core.api.ModelRef
import com.gencode.app.core.api.TeamConfig
import com.gencode.app.core.api.TeamMember
import com.gencode.app.core.api.TeamRunState
import com.gencode.app.core.api.TeamStatus

/** Ekip ayarındaki ilk sorun (başlatmayı / kaydetmeyi engeller). */
enum class TeamProblem { TOO_FEW, TOO_MANY, EMPTY_ROLE, BAD_ROUNDS, EMPTY_STOP_WORD }

/** Ekip ekranının saf (Android'siz, test edilebilir) mantığı. */
object TeamLogic {

    /** İlk açılışta önerilen ekip: kod yazan → inceleyen → test eden. */
    val DEFAULT_MEMBERS = listOf(
        TeamMember("Kod yazan", "İstenen değişikliği yap. Önceki üyelerin geri bildirimlerini uygula."),
        TeamMember("İnceleyen", "Son değişikliği incele; hata, eksik ve iyileştirmeleri madde madde yaz. Kodu sen değiştirme."),
        TeamMember("Test eden", "Değişikliği test et; testleri çalıştır, sonucu ve kalan sorunları yaz."),
    )

    fun defaultConfig() = TeamConfig(members = DEFAULT_MEMBERS)

    /** Kaydedilmiş ekip yoksa önerilen ekip gösterilir. */
    fun draftFrom(saved: TeamConfig): TeamConfig = if (saved.members.isEmpty()) saved.copy(members = DEFAULT_MEMBERS) else saved

    fun addMember(members: List<TeamMember>, role: String): List<TeamMember> =
        if (members.size >= TeamConfig.MAX_MEMBERS) members else members + TeamMember(role)

    fun removeMember(members: List<TeamMember>, index: Int): List<TeamMember> =
        if (index !in members.indices) members else members.filterIndexed { i, _ -> i != index }

    /** [from] sırasındaki üyeyi [to] sırasına taşır; geçersizse liste aynen döner. */
    fun move(members: List<TeamMember>, from: Int, to: Int): List<TeamMember> {
        if (from !in members.indices || to !in members.indices || from == to) return members
        val out = members.toMutableList()
        out.add(to, out.removeAt(from))
        return out
    }

    fun update(members: List<TeamMember>, index: Int, member: TeamMember): List<TeamMember> =
        if (index !in members.indices) members else members.mapIndexed { i, m -> if (i == index) member else m }

    fun setRounds(rounds: Int): Int = rounds.coerceIn(1, TeamConfig.MAX_ROUNDS_LIMIT)

    /** Sunucunun reddedeceği ayarı baştan yakalar; sorun yoksa null. */
    fun validate(config: TeamConfig): TeamProblem? = when {
        config.members.size < TeamConfig.MIN_MEMBERS -> TeamProblem.TOO_FEW
        config.members.size > TeamConfig.MAX_MEMBERS -> TeamProblem.TOO_MANY
        config.members.any { it.role.isBlank() } -> TeamProblem.EMPTY_ROLE
        config.maxRounds !in 1..TeamConfig.MAX_ROUNDS_LIMIT -> TeamProblem.BAD_ROUNDS
        config.stopWord.isBlank() -> TeamProblem.EMPTY_STOP_WORD
        else -> null
    }

    fun canStart(config: TeamConfig, prompt: String, state: TeamRunState?): Boolean =
        state != TeamRunState.RUNNING && prompt.isNotBlank() && validate(config) == null

    /** Gönderilmeden önce metinleri kırpar (boş talimat → null). */
    fun clean(config: TeamConfig): TeamConfig = config.copy(
        members = config.members.map { m ->
            m.copy(role = m.role.trim(), instructions = m.instructions?.trim()?.ifEmpty { null })
        },
        stopWord = config.stopWord.trim(),
        directory = config.directory?.trim()?.ifEmpty { null },
    )

    /** Ekip çalışırken sık, dururken seyrek yoklanır. */
    fun pollIntervalMs(state: TeamRunState?): Long = if (state == TeamRunState.RUNNING) 1_500L else 10_000L

    /** Toplam cevap sınırı (tur × üye). */
    fun turnLimit(status: TeamStatus): Int =
        status.config.maxRounds * status.members.size.coerceAtLeast(1)

    /** İlerleme çubuğu için 0..1. */
    fun progress(status: TeamStatus): Float {
        val limit = turnLimit(status)
        return if (limit <= 0) 0f else (status.turns.toFloat() / limit).coerceIn(0f, 1f)
    }

    /** Modelin görünen adı: OpenCode'un listesinde adı varsa o, yoksa `sağlayıcı/model`. Null: aktif model. */
    fun modelLabel(ref: ModelRef?, available: List<AvailableModel>): String? {
        ref ?: return null
        val m = available.firstOrNull { it.providerId == ref.providerId && it.modelId == ref.modelId }
        return m?.name?.takeIf { it.isNotBlank() } ?: "${ref.providerId}/${ref.modelId}"
    }

    /** Model seçicideki seçenekler: kullanılabilir modeller + listede olmayan mevcut seçim (kaybolmasın). */
    fun modelOptions(current: ModelRef?, available: List<AvailableModel>): List<AvailableModel> {
        val sorted = available.sortedWith(compareBy({ it.providerName ?: it.providerId }, { it.name ?: it.modelId }))
        if (current == null || sorted.any { it.providerId == current.providerId && it.modelId == current.modelId }) return sorted
        return listOf(AvailableModel(current.providerId, current.modelId)) + sorted
    }
}

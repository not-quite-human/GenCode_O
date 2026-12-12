package com.gencode.app.client.team

import com.gencode.app.client.team.data.TeamLogic
import com.gencode.app.client.team.data.TeamProblem
import com.gencode.app.core.api.AvailableModel
import com.gencode.app.core.api.GenCodeJson
import com.gencode.app.core.api.ModelRef
import com.gencode.app.core.api.TeamConfig
import com.gencode.app.core.api.TeamMember
import com.gencode.app.core.api.TeamMemberState
import com.gencode.app.core.api.TeamRunState
import com.gencode.app.core.api.TeamStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamLogicTest {

    private val a = TeamMember("A")
    private val b = TeamMember("B")
    private val c = TeamMember("C")

    @Test
    fun defaultTeamIsCoderReviewerTester() {
        val d = TeamLogic.defaultConfig()
        assertEquals(listOf("Kod yazan", "İnceleyen", "Test eden"), d.members.map { it.role })
        assertNull(TeamLogic.validate(d))
        assertEquals(d.members, TeamLogic.draftFrom(TeamConfig()).members)
        val saved = TeamConfig(listOf(a, b))
        assertEquals(saved, TeamLogic.draftFrom(saved))
    }

    @Test
    fun addRemoveMoveUpdate() {
        var list = listOf(a, b)
        list = TeamLogic.addMember(list, "C")
        assertEquals(listOf("A", "B", "C"), list.map { it.role })
        repeat(10) { list = TeamLogic.addMember(list, "x") }
        assertEquals(TeamConfig.MAX_MEMBERS, list.size)

        list = listOf(a, b, c)
        assertEquals(listOf(c, a, b), TeamLogic.move(list, 2, 0))
        assertEquals(listOf(b, a, c), TeamLogic.move(list, 0, 1))
        assertEquals(list, TeamLogic.move(list, 0, 5))
        assertEquals(listOf(a, c), TeamLogic.removeMember(list, 1))
        assertEquals(list, TeamLogic.removeMember(list, 9))
        assertEquals(TeamMember("Z"), TeamLogic.update(list, 2, TeamMember("Z"))[2])
    }

    @Test
    fun validation() {
        assertEquals(TeamProblem.TOO_FEW, TeamLogic.validate(TeamConfig(listOf(a))))
        assertEquals(TeamProblem.TOO_MANY, TeamLogic.validate(TeamConfig(List(7) { a })))
        assertEquals(TeamProblem.EMPTY_ROLE, TeamLogic.validate(TeamConfig(listOf(a, TeamMember("  ")))))
        assertEquals(TeamProblem.BAD_ROUNDS, TeamLogic.validate(TeamConfig(listOf(a, b), maxRounds = 0)))
        assertEquals(TeamProblem.EMPTY_STOP_WORD, TeamLogic.validate(TeamConfig(listOf(a, b), stopWord = " ")))
        assertEquals(1, TeamLogic.setRounds(-3))
        assertEquals(TeamConfig.MAX_ROUNDS_LIMIT, TeamLogic.setRounds(99))
    }

    @Test
    fun canStartNeedsPromptValidTeamAndNotRunning() {
        val ok = TeamConfig(listOf(a, b))
        assertTrue(TeamLogic.canStart(ok, "iş", TeamRunState.IDLE))
        assertTrue(TeamLogic.canStart(ok, "iş", TeamRunState.FINISHED))
        assertTrue(TeamLogic.canStart(ok, "iş", null))
        assertFalse(TeamLogic.canStart(ok, "  ", TeamRunState.IDLE))
        assertFalse(TeamLogic.canStart(ok, "iş", TeamRunState.RUNNING))
        assertFalse(TeamLogic.canStart(TeamConfig(listOf(a)), "iş", TeamRunState.IDLE))
    }

    @Test
    fun cleanTrimsTexts() {
        val cfg = TeamConfig(
            listOf(TeamMember(" A ", instructions = "  "), TeamMember("B", instructions = " yaz ")),
            stopWord = " SON ",
            directory = " ",
        )
        val c = TeamLogic.clean(cfg)
        assertEquals("A", c.members[0].role)
        assertNull(c.members[0].instructions)
        assertEquals("yaz", c.members[1].instructions)
        assertEquals("SON", c.stopWord)
        assertNull(c.directory)
    }

    @Test
    fun pollingAndProgress() {
        assertTrue(TeamLogic.pollIntervalMs(TeamRunState.RUNNING) < TeamLogic.pollIntervalMs(TeamRunState.IDLE))
        val status = TeamStatus(
            config = TeamConfig(listOf(a, b), maxRounds = 2),
            members = listOf(TeamMemberState(a), TeamMemberState(b)),
            turns = 3,
        )
        assertEquals(4, TeamLogic.turnLimit(status))
        assertEquals(0.75f, TeamLogic.progress(status), 0.0001f)
        assertEquals(1f, TeamLogic.progress(status.copy(turns = 10)), 0.0001f)
    }

    @Test
    fun modelLabelsAndOptions() {
        val available = listOf(
            AvailableModel("groq", "llama", name = "Llama 3.3", providerName = "Groq"),
            AvailableModel("google", "gemini", name = "Gemini", providerName = "Google"),
        )
        assertNull(TeamLogic.modelLabel(null, available))
        assertEquals("Llama 3.3", TeamLogic.modelLabel(ModelRef("groq", "llama"), available))
        assertEquals("x/y", TeamLogic.modelLabel(ModelRef("x", "y"), available))

        assertEquals(listOf("gemini", "llama"), TeamLogic.modelOptions(null, available).map { it.modelId })
        // Listede olmayan mevcut seçim kaybolmaz.
        assertEquals("y", TeamLogic.modelOptions(ModelRef("x", "y"), available).first().modelId)
    }

    @Test
    fun statusJsonFromServerDecodes() {
        val raw = """{"config":{"members":[{"role":"A"},{"role":"B","model":{"providerId":"groq","modelId":"llama"}}],"maxRounds":2,"stopWord":"BİTTİ"},
            "state":"running","members":[{"member":{"role":"A"},"sessionId":"ses_1","active":true}],"currentIndex":0,
            "messages":[{"seq":1,"fromIndex":-1,"toIndex":0,"fromRole":"Sen","toRole":"A","text":"iş","atMillis":5}],"revision":3}"""
        val s = GenCodeJson.instance.decodeFromString(TeamStatus.serializer(), raw)
        assertEquals(TeamRunState.RUNNING, s.state)
        assertEquals("ses_1", s.members[0].sessionId)
        assertEquals("iş", s.messages.single().text)
        assertEquals(ModelRef("groq", "llama"), s.config.members[1].model)
    }
}

package com.gencode.app.server.proxy

import com.gencode.app.core.api.GenCodeEvent
import com.gencode.app.core.api.GenCodeJson
import com.gencode.app.core.api.HistoryEntry
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeHistoryTest {

    private fun parse(json: String) = GenCodeJson.instance.parseToJsonElement(json) as JsonArray

    // order=desc ile gelen sayfa: en yeni önce.
    private val messages = parse(
        """[
          {"id":"msg_a2","type":"assistant","agent":"build","model":{"id":"m","providerID":"p"},"time":{"created":30},
           "content":[
             {"type":"reasoning","text":"düşün"},
             {"type":"text","text":"Bakıyorum."},
             {"type":"tool","id":"call_1","name":"edit","time":{"created":31},
              "state":{"status":"completed","input":{"filePath":"/a.kt","oldString":"x","newString":"y"},
                       "content":[{"type":"text","text":"tamam"}]}},
             {"type":"tool","id":"call_2","name":"bash","time":{"created":32},
              "state":{"status":"error","input":{"command":"ls"},"error":{"type":"x","message":"olmadı"}}},
             {"type":"text","text":"Bitti."}
           ],
           "error":{"type":"provider.quota","message":"kota"}},
          {"id":"msg_u1","type":"user","text":"merhaba","time":{"created":10}},
          {"id":"msg_m","type":"model-switched","time":{"created":20}},
          {"bozuk":true}
        ]""",
    )

    @Test
    fun mapsMessagesOldestFirstWithLiveKeys() {
        val out = OpenCodeHistory.entries("ses_1", messages)

        assertEquals(HistoryEntry.User("msg_u1", "merhaba", 10), out.first())
        val events = out.drop(1).map { (it as HistoryEntry.Event).event }
        assertEquals(GenCodeEvent.ReasoningEnd("ses_1", "msg_a2", 0, "düşün"), events[0])
        // Metin parçaları ayrı sayılır: araçlardan / düşünceden bağımsız 0, 1.
        assertEquals(GenCodeEvent.TextEnd("ses_1", "msg_a2", 0, "Bakıyorum."), events[1])
        assertTrue(events[2] is GenCodeEvent.ToolCalled)
        assertEquals("y", (events[2] as GenCodeEvent.ToolCalled).input["newString"].toString().trim('"'))
        val ok = events[3] as GenCodeEvent.ToolFinished
        assertTrue(ok.success)
        assertEquals("tamam", ok.output)
        assertEquals("edit", ok.name)
        val failed = events[5] as GenCodeEvent.ToolFinished
        assertFalse(failed.success)
        assertEquals("olmadı", failed.error)
        assertEquals(GenCodeEvent.TextEnd("ses_1", "msg_a2", 1, "Bitti."), events[6])
        val err = events[7] as GenCodeEvent.Error
        assertEquals("provider.quota", err.kind)
        assertEquals(8, events.size)
    }

    @Test
    fun unfinishedToolsBecomeStartedOrCalled() {
        val out = OpenCodeHistory.entries(
            "s",
            parse(
                """[{"id":"a","type":"assistant","time":{"created":1},"content":[
                  {"type":"tool","id":"t1","name":"read","time":{"created":1},"state":{"status":"streaming","input":"{"}},
                  {"type":"tool","id":"t2","name":"bash","time":{"created":1},"state":{"status":"running","input":{"command":"ls"},"metadata":{}}}
                ]}]""",
            ),
        ).map { (it as HistoryEntry.Event).event }
        assertEquals(GenCodeEvent.ToolStarted("s", "a", "t1", "read"), out[0])
        assertTrue(out[1] is GenCodeEvent.ToolCalled)
        assertEquals(2, out.size)
    }
}

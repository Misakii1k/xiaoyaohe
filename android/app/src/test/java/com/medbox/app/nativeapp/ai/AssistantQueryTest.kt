package com.medbox.app.nativeapp.ai

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AssistantQueryTest {
    private val stock = AssistantToolExecutionResult(true, "全部", blocks = listOf(
        AssistantCardBlock("stock", "全部", stockItems = listOf("甲", "乙", "丙").mapIndexed { i, name ->
            StockCardItem("$i", name, "余 ${i + 1}片", "状态", if (i == 0) "warn" else "ok", "2028-02-01")
        })
    ))
    private fun query(json: String) = stock.focusQuery("list_my_medications", JSONObject(json))

    @Test fun singleFieldDoesNotLeakOtherRowsOrStatus() {
        val reply = query("""{"medNames":["乙"],"field":"remaining"}""")
        assertEquals("乙 余 2片", reply.summary)
        assertTrue(reply.blocks.isEmpty())
        assertEquals("甲 有效期至 2028-02-01", query("""{"medNames":["甲"],"field":"expiry"}""").summary)
    }

    @Test fun scopedListAndCount() {
        val two = query("""{"medNames":["甲","丙"]}""")
        assertEquals(listOf("甲", "丙"), two.blocks.single().stockItems.map { it.medName })
        val count = query("""{"stock":"low","display":"count"}""")
        assertTrue(count.blocks.isEmpty())
        assertEquals("药品库存 · 1 种", count.summary)
        assertTrue(query("""{"medNames":["丁"]}""").blocks.isEmpty())
    }

    @Test fun statisticsCanBeOneMetric() {
        val result = stock.copy(blocks = listOf(AssistantCardBlock("adherence", "近 7 天", missedCount = 2)))
            .focusQuery("get_adherence_report", JSONObject("""{"field":"missed"}"""))
        assertEquals("近 7 天 · 漏服 2 次", result.summary)
        assertTrue(result.blocks.isEmpty())
    }

    @Test fun schemaOnlyForSupportedReads() {
        assertTrue(JSONObject(querySchema("get_day_plan")).getJSONObject("properties").has("slot"))
        assertTrue(querySchema("edit_inventory").isEmpty())
    }

    @Test fun parallelResponsesKeepTheirOwnArguments() = kotlinx.coroutines.runBlocking {
        val stream = """
            data: {"type":"response.output_item.added","item":{"type":"function_call","id":"i1","call_id":"c1","name":"list_my_medications"}}
            data: {"type":"response.output_item.added","item":{"type":"function_call","id":"i2","call_id":"c2","name":"get_adherence_report"}}
            data: {"type":"response.function_call_arguments.delta","item_id":"i1","delta":"{"}
            data: {"type":"response.function_call_arguments.done","item_id":"i2","arguments":"{\"days\":7}"}
            data: {"type":"response.function_call_arguments.delta","item_id":"i1","delta":"}"}
            data: {"type":"response.completed"}
        """.trimIndent()
        val calls = LlmStreamingClient().parseSseStream(stream.reader().buffered()) { }.toolCalls
        assertEquals("{}", calls.first().argumentsJson)
        assertEquals(7, JSONObject(calls.last().argumentsJson).getInt("days"))
    }
}

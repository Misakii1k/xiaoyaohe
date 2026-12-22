package com.medbox.app.nativeapp.ui.settings

import com.medbox.app.nativeapp.ai.LlmChatMessage
import com.medbox.app.nativeapp.ai.LlmStreamingClient
import com.medbox.app.nativeapp.ai.ReasoningEffort
import com.medbox.app.nativeapp.data.security.NativeSecretStore
import org.json.JSONArray
import org.json.JSONObject
import com.medbox.app.nativeapp.data.security.SecretCipher
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AiProvidersTest {
    @get:Rule val temp = TemporaryFolder()
    private val store by lazy {
        NativeSecretStore(temp.newFolder(), object : SecretCipher {
            override fun encrypt(aad: ByteArray, plaintext: ByteArray) = plaintext.copyOf()
            override fun decrypt(aad: ByteArray, ciphertext: ByteArray) = ciphertext.copyOf()
        })
    }
    private val api by lazy { AiProviders(store) }

    @Test fun reasoningEffortOnlyPersistsOnChat() {
        val p = api.upsert(null, "A", "https://a.example", "fake", "chat", ReasoningEffort.Low)
        assertEquals(ReasoningEffort.Low, AiProviders(store).resolve(AiTask.Chat)?.reasoningEffort)
        api.select(AiTask.Chat, p.id, "chat-b", ReasoningEffort.High)
        api.select(AiTask.Vision, p.id, "vision", ReasoningEffort.Medium)
        assertEquals(ReasoningEffort.High, AiProviders(store).resolve(AiTask.Chat)?.reasoningEffort)
        assertEquals(ReasoningEffort.Default, api.resolve(AiTask.Vision)?.reasoningEffort)
        api.select(AiTask.Chat, p.id, "chat")
        assertEquals(ReasoningEffort.Default, api.resolve(AiTask.Chat)?.reasoningEffort)
    }

    @Test fun reasoningEffortUsesProtocolSpecificParameterAndOmitsDefault() {
        val client = LlmStreamingClient()
        val messages = listOf(LlmChatMessage("user", "hello"))
        for (effort in ReasoningEffort.entries) {
            val chat = client.buildChatCompletionsPayload("test", messages, JSONArray(), effort)
            val responses = client.buildResponsesPayload("test", messages, JSONArray(), effort)
            assertFalse(chat.has("reasoning"))
            assertFalse(responses.has("reasoning_effort"))
            if (effort == ReasoningEffort.Default) {
                assertFalse(chat.has("reasoning_effort"))
                assertFalse(responses.has("reasoning"))
            } else {
                assertEquals(effort.wireValue, chat.getString("reasoning_effort"))
                assertEquals(effort.wireValue, responses.getJSONObject("reasoning").getString("effort"))
            }
        }
    }

    @Test fun unsupportedEffortRetriesOnceAtTheSameHostWithoutOptionalField() = runTest {
        var calls = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("https://a.example/v1/chat/completions", request.url.toString())
            val buffer = okio.Buffer()
            requireNotNull(request.body).writeTo(buffer)
            val payload = JSONObject(buffer.readUtf8())
            val first = calls++ == 0
            if (first) assertEquals("high", payload.getString("reasoning_effort"))
            else assertFalse(payload.has("reasoning_effort"))
            val body = if (first) """{"error":"unknown reasoning_effort"}"""
                else """{"choices":[{"message":{"content":"ok"}}]}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (first) 400 else 200).message("test").body(body.toResponseBody()).build()
        }.build()
        val result = LlmStreamingClient(http).streamChat(
            "https://a.example/v1", "fake", "chat", listOf(LlmChatMessage("user", "hello")),
            JSONArray(), reasoningEffort = ReasoningEffort.High
        ) {}
        assertEquals(2, calls)
        assertEquals("ok", result.content)
    }

    @Test fun oldSingleRecordIsReadWithoutOverwritingOrResurrectingIt() {
        val old = """{"provider":"A","baseUrl":"https://a.example/v1","apiKey":"fake-old","model":"vision-a"}"""
        store.put(NativeSecretStore.Keys.AI_LLM_CONFIG, old)
        assertEquals("vision-a", api.resolve(AiTask.Chat)?.model)
        assertEquals("fake-old", api.resolve(AiTask.Vision)?.apiKey)
        assertNull(api.resolve(AiTask.Enhance))
        assertFalse(store.contains(AiProviders.STORAGE_KEY))
        assertFalse(api.read().toString().contains("fake-old"))
        api.remove(api.read().providers.single().id)
        assertEquals(old, store.get(NativeSecretStore.Keys.AI_LLM_CONFIG))
        assertTrue(AiProviders(store).read().providers.isEmpty())
        assertNull(api.resolve(AiTask.Chat))
    }

    @Test fun webSettingsKeepActiveProviderAndIndependentImageService() {
        store.put(NativeSecretStore.Keys.AI_LLM_CONFIG, """{"activeId":"b","providers":[
            {"id":"a","label":"A","baseUrl":"https://a.example","apiKey":"fake-a","model":"a"},
            {"id":"b","label":"B","baseUrl":"https://b.example/v1","apiKey":"fake-b","model":"b","protocol":"responses"}]}""")
        store.put(NativeSecretStore.Keys.AI_IMAGE_PROFILES, """[{"name":"C","baseUrl":"https://c.example","apiKey":"fake-c","model":"c"}]""")
        store.put(NativeSecretStore.Keys.AI_IMAGE_CONFIG, """{"enabled":true,"baseUrl":"https://c.example","apiKey":"fake-c","model":"c"}""")
        assertEquals(listOf("A", "B", "C"), api.read().providers.map { it.label })
        assertEquals("https://b.example/v1/responses", api.resolve(AiTask.Chat)?.baseUrl)
        assertEquals("fake-b", api.resolve(AiTask.Vision)?.apiKey)
        assertEquals("fake-c", api.resolve(AiTask.Enhance)?.apiKey)
        api.clear(AiTask.Vision)
        assertNull(api.resolve(AiTask.Vision))
        assertEquals("b", api.resolve(AiTask.Chat)?.model)
    }

    @Test fun jobsKeepIndependentProviderAndModelAndNeverSwitchImplicitly() {
        val a = api.upsert(null, "A", "https://a.example/v1/responses", "fake-a", "chat")
        val b = api.upsert(null, "B", "https://b.example", "fake-b")
        api.select(AiTask.Vision, b.id, "read-label")
        api.select(AiTask.Enhance, a.id, "image")
        assertEquals("https://a.example/v1", api.resolve(AiTask.Enhance)?.baseUrl)
        assertEquals("chat", api.resolve(AiTask.Chat)?.model)
        assertEquals("image", api.resolve(AiTask.Enhance)?.model)
        assertEquals("fake-b", api.resolve(AiTask.Vision)?.apiKey)
        api.upsert(a.id, "new", a.baseUrl, "")
        assertEquals("fake-a", api.resolve(AiTask.Chat)?.apiKey)
        assertThrows(IllegalArgumentException::class.java) { api.upsert(a.id, "new", "https://b.example", "") }
        api.upsert(a.id, "new", "https://c.example", "fake-c")
        assertNull(api.resolve(AiTask.Chat))
        assertNull(api.resolve(AiTask.Enhance))
        assertEquals("fake-b", api.resolve(AiTask.Vision)?.apiKey)
    }

    @Test fun invalidAddressKeyOrModelCannotPartiallyUpdate() {
        for (url in listOf("http://a.example", "https://a.example?token=fake", "https://user@a.example", "https://a.example/#part")) {
            assertThrows(IllegalArgumentException::class.java) { api.upsert(null, "A", url, "fake") }
        }
        assertThrows(IllegalArgumentException::class.java) { api.upsert(null, "A", "https://a.example", "a\nb") }
        assertThrows(IllegalArgumentException::class.java) { api.upsert(null, "A", "https://a.example", "fake", "x".repeat(257)) }
        assertTrue(api.read().providers.isEmpty())
    }

    @Test fun listUsesSavedKeyOnlyForSameEndpointAndRejectsRedirects() = runTest {
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            val req = chain.request()
            assertEquals("https://a.example/v1/models", req.url.toString())
            assertEquals("Bearer fake-secret", req.header("Authorization"))
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("test")
                .code(if (calls == 1) 200 else 302)
                .header("Location", "https://b.example")
                .body("""{"data":[{"id":"z"},{"id":"a"},{"id":"z"},{"id":"fake-secret"}]}""".toResponseBody())
                .build()
        }.build()
        val repo = AiProviders(store, client)
        val p = repo.upsert(null, "A", "https://a.example/v1/chat/completions", "fake-secret")
        assertEquals(listOf("a", "z"), repo.listModels(p.id, p.baseUrl, ""))
        assertTrue(runCatching { repo.listModels(p.id, "https://b.example", "") }.isFailure)
        val failure = runCatching { repo.listModels(p.id, p.baseUrl, "") }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertFalse(failure.toString().contains("fake-secret"))
        assertEquals(2, calls)
    }
}

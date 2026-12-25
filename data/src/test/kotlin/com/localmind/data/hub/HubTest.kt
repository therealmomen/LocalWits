package com.localmind.data.hub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HubTest {
    private val answer = """[
        {"id":"litert-community/gemma-4-E2B-it-litert-lm","sha":"a1","downloads":900,"likes":5,"gated":false,"pipeline_tag":"image-text-to-text",
         "tags":["litert-lm","license:apache-2.0"],"lastModified":"2026-11-16T07:52:09.000Z","new":1,
         "siblings":[{"rfilename":"README.md"},{"rfilename":"gemma-4-E2B-it.litertlm"},{"rfilename":"gemma-4-E2B-it-web.litertlm"},{"rfilename":"gemma-4-E2B-it_Google_Tensor_G5.litertlm"}]},
        {"id":"someone/Huihui-Qwen3.5-2B-abliterated","sha":"b2","downloads":50,"likes":9,"gated":"auto","tags":["license:mit"],
         "lastModified":"2026-12-16T07:52:09.000Z","siblings":[{"rfilename":"model q8.litertlm"}]},
        {"id":"someone/whisper-LiteRT","sha":"c3","pipeline_tag":"automatic-speech-recognition","gated":"manual","siblings":[{"rfilename":"w.litertlm"}]},
        {"id":"someone/only-for-a-chip","sha":"d4","siblings":[{"rfilename":"m.qualcomm.sm8750.litertlm"}]}
    ]"""
    private val models = HuggingFace.parseModels(answer)

    @Test
    fun `reads the list and leaves out what does not run here`() {
        assertEquals(listOf("gemma-4-E2B-it", "Huihui-Qwen3.5-2B-abliterated", "whisper"), models.map { it.name })
        assertEquals(listOf("gemma-4-E2B-it.litertlm"), models[0].files)
        assertEquals(listOf(false, true, true), models.map { it.needsLogin })
        assertEquals("apache-2.0", models[0].licence)
        assertEquals(listOf(Family.GEMMA, Family.QWEN, null), models.map { it.family })
    }

    @Test
    fun `filters by what the page says`() {
        fun ids(filter: HubFilter) = filter.candidates(models).map { it.sha }
        assertEquals("speech recognition does not chat", listOf("a1", "b2"), ids(HubFilter()))
        assertEquals(listOf("b2", "a1"), ids(HubFilter(sort = HubSort.LIKES)))
        assertEquals(listOf("b2", "a1"), ids(HubFilter(sort = HubSort.UPDATED)))
        assertEquals(listOf("b2"), ids(HubFilter(uncensored = true)))
        assertEquals(emptyList<String>(), ids(HubFilter(uncensored = true, noLogin = true)))
        assertEquals(listOf("a1"), ids(HubFilter(query = "GEMMA e2b")))
        assertEquals(listOf("a1"), ids(HubFilter(family = Family.GEMMA, licence = "apache-2.0")))
    }

    @Test
    fun `filters by what the files say`() {
        val details = HubDetails(listOf(HubFile("a", 1000), HubFile("b", 5000)), FileFacts(chats = true, sees = true, runsOnGpu = true))
        assertTrue(HubFilter(sees = true, gpu = true).accepts(details, 0))
        assertFalse(HubFilter(thinks = true).accepts(details, 0))
        assertTrue(HubFilter(fits = true).accepts(details, 2000))
        assertFalse(HubFilter(fits = true).accepts(details, 500))
        assertFalse(HubFilter(maxBytes = 999).accepts(details, 9999))
        val unknown = details.copy(facts = null)
        assertTrue(HubFilter().accepts(unknown, 0))
        assertFalse("unknown is not a yes", HubFilter(sees = true).accepts(unknown, 0))
        assertFalse(HubFilter().accepts(details.copy(facts = FileFacts(chats = false)), 0))
    }

    @Test
    fun `reads sizes and checksums, the smallest file first`() {
        val files = HuggingFace.parseFiles(
            """{"id":"a/b","siblings":[{"rfilename":"big.litertlm","size":9,"lfs":{"sha256":"ff","size":9}},{"rfilename":"small.litertlm","size":3},{"rfilename":"README.md","size":1}]}""",
        )
        assertEquals(listOf(HubFile("small.litertlm", 3), HubFile("big.litertlm", 9, "ff")), files.files)
    }

    @Test
    fun `finds the models and the vision parts among GGUF files`() {
        val details = HuggingFace.parseFiles(
            """{"id":"a/b","siblings":[{"rfilename":"m-Q8_0.gguf","size":9},{"rfilename":"m-Q4_0.gguf","size":5},{"rfilename":"mmproj-F16.gguf","size":2},
                {"rfilename":"big-00001-of-00002.gguf","size":7},{"rfilename":"imatrix.gguf","size":1},{"rfilename":"mtp-m.gguf","size":1}]}""",
            ModelFormat.GGUF,
        )
        assertEquals(listOf("m-Q4_0.gguf", "m-Q8_0.gguf"), details.files.map { it.path })
        assertEquals(listOf("mmproj-F16.gguf"), details.projectors.map { it.path })
    }

    @Test
    fun `helpers and patches are no models`() {
        fun found(path: String) = HuggingFace.parseFiles("""{"id":"a/b","siblings":[{"rfilename":"$path","size":1}]}""", ModelFormat.GGUF).files.size
        for (path in listOf("MTP/dflash-Q-Q4_K_M.gguf", "dspark-Mini-Q8_0.gguf", "MTP/mtp-Q-Q4_K.gguf", "Q-Uncensored-LoRA.gguf", "Q-P3-LoRA-r2-F16.gguf")) {
            assertEquals(path, 0, found(path))
        }
        for (path in listOf("Gemma4-Balanced-MTP-Q4_K_M.gguf", "UD-Q4/Mini-UD-IQ1_S.gguf", "Explorative-7B-Q4_0.gguf")) assertEquals(path, 1, found(path))
    }

    @Test
    fun `reads what GGUF pages tell about the file`() {
        val models = HuggingFace.parseGguf(
            """[{"id":"a/Qwen-GGUF","sha":"1","gated":false,"gguf":{"architecture":"qwen3","chat_template":"{% if tools %}{% if enable_thinking %}"}},
                {"id":"a/embed-GGUF","sha":"2","gguf":{"architecture":"nomic-bert"}}]""",
        )
        assertEquals("Qwen", models[0].name)
        assertEquals(FileFacts(chats = true, thinks = true, usesTools = true), models[0].facts)
        assertEquals(false, models[1].facts?.chats)
    }

    @Test
    fun `asks Hugging Face for the filters it knows`() {
        val url = HuggingFace.ggufUrl(HubFilter(ModelFormat.GGUF, "tiny & fast", licence = "mit", noLogin = true, family = Family.QWEN), "uncensored")
        assertTrue(url, "&search=tiny+%26+fast+Qwen+uncensored&filter=license%3Amit&gated=false" in url)
    }

    @Test
    fun `addresses of files are safe`() {
        assertEquals("https://huggingface.co/a/b/resolve/c/d/e%20f%23.litertlm", HuggingFace.fileUrl("a/b", "c", "d/e f#.litertlm"))
    }

    @Test
    fun `speculative decoding can be filtered, also in lists of older versions`() {
        val old = kotlinx.serialization.json.Json.decodeFromString<FileFacts>("""{"chats":true,"guessesAhead":true}""")
        assertTrue(old.speculativeDecoding)
        val filter = HubFilter(speculativeDecoding = true)
        fun details(facts: FileFacts) = HubDetails(listOf(HubFile("m.litertlm", 1)), facts)
        assertTrue(filter.accepts(details(old), 10))
        assertFalse(filter.accepts(details(FileFacts(chats = true)), 10))
    }

    @Test
    fun `reads the size of a model from its name`() {
        fun size(name: String) = HubModel("a/$name", "1").parameters
        assertEquals(600_000_000L, size("Qwen3-0.6B-GGUF"))
        assertEquals(270_000_000L, size("gemma-3-270m-it"))
        assertEquals(2_000_000_000L, size("gemma-4-E2B-it-litert-lm"))
        assertEquals(35_000_000_000L, size("Qwen3.5-35B-A3B"))
        assertEquals(56_000_000_000L, size("Mixtral-8x7B"))
        for (name in listOf("model-4bit", "Phi-4-mini", "v2.5")) assertEquals(name, null, size(name))
        assertEquals("the page knows better", 751_000_000L, HubModel("a/Qwen3-0.6B", "1", statedParameters = 751_000_000).parameters)
        assertEquals("a helper", 35_000_000_000L, HubModel("a/Qwen4-35B-A3B", "1", statedParameters = 26_817_024).parameters)
    }

    @Test
    fun `reads the quantization from the file name`() {
        fun of(path: String) = HubFile(path, 1).let { it.quantization to it.bits }
        assertEquals("Q4_K_M" to 4, of("x/Qwen3-0.6B-Q4_K_M.gguf"))
        assertEquals("IQ2_XXS" to 2, of("Mini-UD-IQ2_XXS.gguf"))
        assertEquals("Q8_0" to 8, of("m-q8_0.gguf"))
        assertEquals("BF16" to 16, of("m-BF16.gguf"))
        assertEquals("Q8" to 8, of("Gemma3-1B-IT_multi-prefill-seq_q8_ekv1280.litertlm"))
        assertEquals("int4" to 4, of("gemma3-1b-it-int4.litertlm"))
        assertEquals("int4" to 4, of("Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm"))
        assertEquals(null to null, of("Qwen3-0.6B.litertlm"))
    }

    @Test
    fun `filters by parameters, context and quantization`() {
        val model = HubModel("a/Qwen3-4B", "1", format = ModelFormat.GGUF, contextLength = 32768)
        val details = HubDetails(listOf(HubFile("m-Q4_0.gguf", 900), HubFile("m-Q8_0.gguf", 1900)), FileFacts(chats = true))
        assertTrue(HubFilter(parameters = ParameterRange.MIDDLE, minContext = 32768).mayAccept(model))
        assertFalse(HubFilter(parameters = ParameterRange.SMALL).mayAccept(model))
        assertFalse(HubFilter(minContext = 131072).mayAccept(model))
        assertFalse("unknown is not a yes", HubFilter(parameters = ParameterRange.TINY).mayAccept(HubModel("a/Phi-4-mini", "1")))
        assertTrue(HubFilter(bits = 8).accepts(details, 1000, model))
        assertFalse("the file that fits has 4 bits", HubFilter(bits = 8, fits = true).accepts(details, 1000, model))
        val litert = HubDetails(listOf(HubFile("m.litertlm", 1)), FileFacts(chats = true, contextLength = 4096))
        assertTrue(HubFilter(minContext = 4096).accepts(litert, 0, HubModel("a/b", "1")))
        assertFalse(HubFilter(minContext = 8192).accepts(litert, 0, HubModel("a/b", "1")))
    }

    @Test
    fun `a page that describes a helper does not hide the model`() {
        val model = HuggingFace.parseGguf("""[{"id":"a/Tiel-Coder-35B-MTP","sha":"1","gguf":{"architecture":"clip","total":446571248}}]""").single()
        assertEquals(listOf<Any?>(true, null, 35_000_000_000L), listOf(model.facts?.chats, model.architecture, model.parameters))
    }

    @Test
    fun `other filters need no new search`() {
        val filter = HubFilter(ModelFormat.GGUF, "tiny", sees = true, noLogin = true)
        assertEquals(filter, filter.copy(bits = 4, minContext = 4096, parameters = ParameterRange.TINY, fits = true, thinks = true).search)
        assertFalse(filter == filter.copy(query = "small").search)
    }

    @Test
    fun `reads the page of a GGUF model and its base`() {
        val model = HuggingFace.parseGguf(
            """[{"id":"a/Q-GGUF","sha":"1","tags":["base_model:Qwen/Q","base_model:quantized:Qwen/Q"],"gguf":{"architecture":"qwen3","total":751632384,"context_length":40960,"chat_template":"{{x}}"}}]""",
        ).single()
        assertEquals(listOf("Qwen/Q"), model.baseModels)
        assertEquals(listOf<Any?>("qwen3", 751632384L, 40960, "{{x}}"), listOf(model.architecture, model.parameters, model.contextLength, model.chatTemplate))
    }

    @Test
    fun `reads the beginning of GGUF files`() {
        fun head(name: String) = GgufHead.parse(checkNotNull(javaClass.getResource("/$name.gguf-head")).readBytes())
        assertEquals(GgufHead("qwen3", 40960, 28L * 128 * 8 * 4), head("qwen3-0.6b"))
        assertEquals("gemma4", head("gemma4-e2b")?.architecture)
        println("Gemma 4: ${head("gemma4-e2b")}")
        assertEquals(null, GgufHead.parse(ByteArray(100)))
    }
}

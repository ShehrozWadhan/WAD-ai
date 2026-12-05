package android.llama.cpp

import androidx.compose.runtime.mutableStateOf
import com.wad.local.NativeEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import org.json.JSONArray
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** WAD replacement for the original Iris inference adapter. Maintains Iris's public API. */
class LLamaAndroid {
    private val worker = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val busy = AtomicBoolean(false)
    private val sending = mutableStateOf(false)
    @Volatile private var file = ""
    @Volatile private var threads = 4
    @Volatile private var k = 20
    @Volatile private var p = .9f
    @Volatile private var temperature = .7f
    @Volatile var thinking = false
    @Volatile var contextTokens = 4096
    @Volatile var maxTokens = 1024
    fun getIsSending(): Boolean = sending.value
    fun getIsMarked(): Boolean = false
    fun getIsCompleteEOT(): Boolean = true
    fun send_eot_str(): String = "<|im_end|>"
    fun stopTextGeneration() { if (busy.get()) NativeEngine.cancel() }
    suspend fun load(pathToModel: String, userThreads: Int, topK: Int, topP: Float, temp: Float) = withContext(worker) {
        check(File(pathToModel).name == "Qwen3-0.6B-Q8_0.gguf" && File(pathToModel).length() == 639446688L) { "Verified WAD model is missing" }
        file = pathToModel
        threads = userThreads.coerceIn(1, 8)
        k = topK.coerceIn(1, 100)
        p = topP.coerceIn(.05f, 1f)
        temperature = temp.coerceIn(.05f, 2f)
    }
    suspend fun unload() { stopTextGeneration(); withContext(worker) { file = "" } }
    suspend fun getTemplate(messages: List<Map<String, String>>): String {
        val turns = mutableListOf<String>()
        var previous = ""
        messages.forEach { m ->
            val role = when (m["role"]) { "user" -> "user"; "assistant", "codeBlock" -> "assistant"; else -> "" }
            if (role.isNotEmpty()) {
                if (role == previous && turns.isNotEmpty()) turns[turns.lastIndex] += "\n" + (m["content"] ?: "")
                else if (turns.isNotEmpty() || role == "user") { turns.add(m["content"] ?: ""); previous = role }
            }
        }
        if (turns.size % 2 == 0 && turns.isNotEmpty()) turns.removeAt(turns.lastIndex)
        return JSONArray(turns).toString()
    }
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun send(message: String): Flow<String> = channelFlow {
        check(file.isNotEmpty()) { "Model not ready" }
        check(busy.compareAndSet(false, true)) { "Already generating" }
        sending.value = true
        NativeEngine.resetCancel()
        val task = launch(worker) {
            try {
                val json = JSONArray(message)
                val turns = Array(json.length()) { json.getString(it).toByteArray(Charsets.UTF_8) }
                val decoder = StandardCharsets.UTF_8.newDecoder()
                var carry = ByteArray(0)
                val result = NativeEngine.generate(file, turns, thinking, contextTokens, maxTokens.coerceAtMost(contextTokens / 2), temperature, threads, k, p) { bytes ->
                    val input = ByteBuffer.wrap(carry + bytes)
                    val output = CharBuffer.allocate(input.remaining() * 2 + 2)
                    decoder.decode(input, output, false).throwExceptionIfError()
                    carry = ByteArray(input.remaining()).also { input.get(it) }
                    output.flip()
                    if (output.hasRemaining() && trySendBlocking(output.toString()).isFailure) NativeEngine.cancel()
                }
                if (result !in listOf("done", "limit", "stopped")) throw IllegalStateException(result ?: "Inference failed")
                close()
            } catch (e: Throwable) { close(e) }
            finally { busy.set(false); sending.value = false }
        }
        awaitClose { if (task.isActive) NativeEngine.cancel() }
    }
    private fun java.nio.charset.CoderResult.throwExceptionIfError() { if (isError) throwException() }
    suspend fun myCustomBenchmark(): Flow<String> = send(JSONArray(listOf("Explain how plants grow.")).toString())
    suspend fun bench(pp: Int, tg: Int, pl: Int, nr: Int = 1): String = "Use the WAD chat to measure generation speed."
    companion object { private val instance = LLamaAndroid(); fun instance() = instance }
}

package com.jerreader.shared.parity

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/** Reads shared/parity/<name>; Gradle runs host tests from the module directory, so walk up to find it. */
object Fixtures {
    fun load(name: String): JSONObject {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            for (candidate in listOf(File(dir, "parity/$name"), File(dir, "shared/parity/$name"))) {
                if (candidate.isFile) return JSONObject(candidate.readText(Charsets.UTF_8))
            }
            dir = dir.parentFile
        }
        error("parity fixture $name not found")
    }
}

fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
fun JSONObject.strOrNull(key: String): String? = if (isNull(key)) null else getString(key)
fun JSONObject.intOrNull(key: String): Int? = if (isNull(key)) null else getInt(key)

/** Runs a suspend block to completion without kotlinx.coroutines (the blocks under test never really suspend). */
fun <T> runSuspend(block: suspend () -> T): T {
    var result: Result<T>? = null
    block.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
    return checkNotNull(result) { "suspend block did not complete synchronously" }.getOrThrow()
}

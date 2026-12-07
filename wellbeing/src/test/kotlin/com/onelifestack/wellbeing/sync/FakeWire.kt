package com.onelifestack.wellbeing.sync

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import java.io.IOException

/**
 * A server in an interceptor: records each request and answers from [answers] in order (no sockets). A small copy of
 * core's test `FakeWire` (test sources aren't shared between modules).
 */
class FakeWire {
    class Seen(val request: Request, val body: String) {
        val json get() = JSONObject(body)
        val path: String get() = request.url.encodedPath + (request.url.encodedQuery?.let { "?$it" } ?: "")
    }

    class Answer(val code: Int, val body: String = "", val fail: Boolean = false)

    val seen = mutableListOf<Seen>()

    /** Runs as each request arrives, before it is answered (another caller acting meanwhile). */
    var onRequest: (Request) -> Unit = {}
    val answers = ArrayDeque<Answer>()

    fun answer(code: Int, body: String = "") = apply { answers += Answer(code, body) }
    fun dropConnection() = apply { answers += Answer(0, fail = true) }

    val client: OkHttpClient = OkHttpClient.Builder().addInterceptor(
        Interceptor { chain ->
            val req = chain.request()
            val text = req.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            seen += Seen(req, text)
            onRequest(req)
            val a = answers.removeFirstOrNull() ?: Answer(500, """{"code":"no_answer"}""")
            if (a.fail) throw IOException("dropped")
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(a.code).message("x")
                .body(a.body.toResponseBody("application/json".toMediaType())).build()
        },
    ).build()
}

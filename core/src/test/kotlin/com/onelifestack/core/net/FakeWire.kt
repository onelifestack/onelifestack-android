package com.onelifestack.core.net

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.buffer
import org.json.JSONObject
import java.io.IOException

/** A server in an interceptor: records each request and answers from [answers] in order (no sockets). */
class FakeWire {
    class Seen(val request: Request, val body: String) {
        val json get() = JSONObject(body)
        fun header(name: String): String? = request.header(name)
    }

    class Answer(
        val code: Int,
        val body: String = "",
        val headers: Map<String, String> = emptyMap(),
        val fail: Boolean = false,
        val dropBody: Boolean = false,
    )

    /** The status line arrives, then the connection drops while the body is read. */
    fun dropMidBody() = apply { answers += Answer(200, dropBody = true) }

    val seen = mutableListOf<Seen>()
    val answers = ArrayDeque<Answer>()

    /** Called on OkHttp's thread as each request arrives, before it is answered. */
    @Volatile var onRequest: ((Seen) -> Unit)? = null

    fun answer(code: Int, body: String = "", headers: Map<String, String> = emptyMap()) = apply { answers += Answer(code, body, headers) }
    fun dropConnection() = apply { answers += Answer(0, fail = true) }

    val client: OkHttpClient = OkHttpClient.Builder().addInterceptor(
        Interceptor { chain ->
            val req = chain.request()
            val text = req.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            seen += Seen(req, text)
            onRequest?.invoke(seen.last())
            val a = answers.removeFirstOrNull() ?: Answer(500, """{"code":"no_answer"}""")
            if (a.fail) throw IOException("dropped")
            val body = if (a.dropBody) {
                object : okhttp3.ResponseBody() {
                    override fun contentType() = "application/json".toMediaType()
                    override fun contentLength() = -1L
                    override fun source(): okio.BufferedSource = object : okio.Source {
                        override fun read(sink: Buffer, byteCount: Long): Long = throw IOException("reset")
                        override fun timeout() = okio.Timeout.NONE
                        override fun close() = Unit
                    }.buffer()
                }
            } else {
                a.body.toResponseBody("application/json".toMediaType())
            }
            val b = Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(a.code).message("x").body(body)
            a.headers.forEach { (k, v) -> b.addHeader(k, v) }
            b.build()
        },
    ).build()
}

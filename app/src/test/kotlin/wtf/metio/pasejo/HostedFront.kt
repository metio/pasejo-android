// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import org.json.JSONObject

/**
 * The hosted service's founding by invitation in front of a local pasejo
 * server, which takes no founding requests itself: `GET /v1/me` gains the
 * verdict and the request's state, `POST /v1/founding/request` takes a
 * request with the hosted service's answers, and every other request goes
 * through to the server unchanged. [decide] stands for the operator.
 */
class HostedFront(private val backend: String) : AutoCloseable {
    private val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val url: String

    private var granted = false

    /** The waiting or last decided request: `null` while it waits, else whether it was granted. */
    private var request: Pair<String?, Boolean?>? = null

    /** The notes of every request the front accepted, oldest first. */
    val notes = mutableListOf<String?>()

    init {
        http.createContext("/") { exchange -> exchange.use { answer(it) } }
        http.start()
        url = "http://127.0.0.1:${http.address.port}"
    }

    /** The operator decides the waiting request; a grant lets the account found organizations. */
    @Synchronized
    fun decide(grant: Boolean) {
        request = request?.copy(second = grant)
        granted = grant
    }

    @Synchronized
    private fun status(): String = when {
        granted -> "granted"
        request == null -> "none"
        request?.second == null -> "pending"
        else -> "declined"
    }

    private fun answer(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        if (exchange.requestMethod == "POST" && path == "/v1/founding/request") return requested(exchange)
        val (status, headers, body) = forward(exchange)
        val answered = if (exchange.requestMethod == "GET" && path == "/v1/me" && status == 200) {
            JSONObject(String(body))
                .put("org_creation", if (granted) "allowed" else "forbidden")
                .put("founding_request", status())
                .put("invite_only", true)
                .toString().toByteArray()
        } else {
            body
        }
        headers.forEach { (name, values) -> values.forEach { exchange.responseHeaders.add(name, it) } }
        exchange.sendResponseHeaders(status, if (answered.isEmpty()) -1 else answered.size.toLong())
        if (answered.isNotEmpty()) exchange.responseBody.write(answered)
    }

    /** The hosted service's rules: one waiting request per account, none once granted. */
    @Synchronized
    private fun requested(exchange: HttpExchange) {
        val body = exchange.requestBody.readBytes()
        val note = JSONObject(String(body).ifEmpty { "{}" }).optString("note", "").trim().ifEmpty { null }
        when (status()) {
            "pending", "granted" -> reply(exchange, 409, JSONObject().put("code", "conflict").put("message", "no request now").toString())
            else -> {
                request = note to null
                notes += note
                reply(exchange, 200, "\"pending\"")
            }
        }
    }

    private fun reply(exchange: HttpExchange, status: Int, json: String) {
        val bytes = json.toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.write(bytes)
    }

    /** Sends the request on to the server and reads its answer, following no redirect. */
    private fun forward(exchange: HttpExchange): Triple<Int, Map<String, List<String>>, ByteArray> {
        val connection = URI(backend + exchange.requestURI.toString()).toURL().openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.requestMethod = exchange.requestMethod
        exchange.requestHeaders.forEach { (name, values) ->
            if (name.lowercase() !in HOP_HEADERS) values.forEach { connection.addRequestProperty(name, it) }
        }
        val body = exchange.requestBody.readBytes()
        if (body.isNotEmpty()) {
            connection.doOutput = true
            connection.outputStream.use { it.write(body) }
        }
        val status = connection.responseCode
        val stream = if (status >= 400) connection.errorStream else connection.inputStream
        val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
        val headers = connection.headerFields
            .filterKeys { it != null && it.lowercase() !in HOP_HEADERS }
            .mapKeys { it.key!! }
        return Triple(status, headers, bytes)
    }

    override fun close() = http.stop(0)

    private companion object {
        val HOP_HEADERS = setOf("host", "content-length", "connection", "transfer-encoding", "keep-alive")
    }
}

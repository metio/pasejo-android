// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.Device

private fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

private fun random(size: Int) = ByteArray(size).also(SecureRandom()::nextBytes)

/** The parameters of a query string or a form body. */
private fun parameters(text: String?): Map<String, String> = text.orEmpty().split('&').filter { it.isNotEmpty() }.associate {
    val (key, value) = (it.split('=', limit = 2) + "").take(2)
    URLDecoder.decode(key, Charsets.UTF_8) to URLDecoder.decode(value, Charsets.UTF_8)
}

/** One HTTP answer, read without following redirects. */
data class Reply(val status: Int, val location: String?, val body: String)

/** Sends one request and reads its answer, following no redirect. */
fun request(url: String, form: Map<String, String>? = null): Reply {
    val connection = URI(url).toURL().openConnection() as HttpURLConnection
    connection.instanceFollowRedirects = false
    if (form != null) {
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        val body = form.entries.joinToString("&") { (key, value) ->
            URLEncoder.encode(key, Charsets.UTF_8) + "=" + URLEncoder.encode(value, Charsets.UTF_8)
        }
        connection.outputStream.use { it.write(body.toByteArray()) }
    }
    val status = connection.responseCode
    val stream = if (status >= 400) connection.errorStream else connection.inputStream
    val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
    return Reply(status, connection.getHeaderField("Location"), body)
}

/** Posts `body` as JSON with a bearer `token`, as a company directory does. */
fun postJson(url: String, token: String, body: JSONObject): Reply {
    val connection = URI(url).toURL().openConnection() as HttpURLConnection
    connection.requestMethod = "POST"
    connection.doOutput = true
    connection.setRequestProperty("Content-Type", "application/scim+json")
    connection.setRequestProperty("Authorization", "Bearer $token")
    connection.outputStream.use { it.write(body.toString().toByteArray()) }
    val status = connection.responseCode
    val stream = if (status >= 400) connection.errorStream else connection.inputStream
    return Reply(status, null, stream?.bufferedReader()?.use { it.readText() }.orEmpty())
}

/**
 * An OpenID Connect provider that signs in whoever [subject] names at
 * once, as `<subject>@example.com`, with Ed25519-signed ID tokens. It
 * checks the PKCE verifier and the redirect as a real provider does.
 */
class OidcProvider : AutoCloseable {
    private val keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val issuer = "http://127.0.0.1:${http.address.port}"

    @Volatile
    var subject = "nobody"

    private class Code(val nonce: String, val challenge: String, val redirect: String, val subject: String)

    private val codes = ConcurrentHashMap<String, Code>()

    init {
        http.createContext("/.well-known/openid-configuration") { json(it, discovery()) }
        http.createContext("/jwks") { json(it, JSONObject().put("keys", JSONArray().put(jwk()))) }
        http.createContext("/authorize", ::authorize)
        http.createContext("/token", ::token)
        http.executor = Executors.newCachedThreadPool()
        http.start()
    }

    private fun discovery() = JSONObject()
        .put("issuer", issuer)
        .put("authorization_endpoint", "$issuer/authorize")
        .put("token_endpoint", "$issuer/token")
        .put("jwks_uri", "$issuer/jwks")

    /** The raw public key is the last 32 bytes of its X.509 encoding. */
    private fun jwk() = JSONObject()
        .put("kty", "OKP")
        .put("crv", "Ed25519")
        .put("x", b64(keys.public.encoded.takeLast(32).toByteArray()))
        .put("kid", "idp-1")
        .put("alg", "EdDSA")
        .put("use", "sig")

    private fun authorize(exchange: HttpExchange) {
        val query = parameters(exchange.requestURI.rawQuery)
        val code = b64(random(16))
        val redirect = query.getValue("redirect_uri")
        codes[code] = Code(query.getValue("nonce"), query.getValue("code_challenge"), redirect, subject)
        val separator = if ('?' in redirect) '&' else '?'
        val location = "$redirect${separator}code=$code&state=${URLEncoder.encode(query.getValue("state"), Charsets.UTF_8)}"
        exchange.responseHeaders.add("Location", location)
        exchange.sendResponseHeaders(302, -1)
        exchange.close()
    }

    private fun token(exchange: HttpExchange) {
        val form = parameters(exchange.requestBody.bufferedReader().readText())
        val code = codes.remove(form["code"])
        val verifier = form["code_verifier"].orEmpty().toByteArray()
        if (code == null || b64(MessageDigest.getInstance("SHA-256").digest(verifier)) != code.challenge || form["redirect_uri"] != code.redirect) {
            return json(exchange, JSONObject().put("error", "invalid_grant"), 400)
        }
        val now = System.currentTimeMillis() / 1000
        val claims = JSONObject()
            .put("iss", issuer)
            .put("sub", code.subject)
            .put("aud", "pasejo")
            .put("iat", now)
            .put("exp", now + 86_400)
            .put("nonce", code.nonce)
            .put("email", "${code.subject}@example.com")
            .put("email_verified", true)
            .put("name", code.subject.replaceFirstChar { it.uppercase() })
        json(exchange, JSONObject().put("access_token", "x").put("token_type", "Bearer").put("id_token", jwt(claims)))
    }

    private fun jwt(claims: JSONObject): String {
        val header = JSONObject().put("alg", "EdDSA").put("typ", "JWT").put("kid", "idp-1")
        val input = b64(header.toString().toByteArray()) + "." + b64(claims.toString().toByteArray())
        val signature = Signature.getInstance("Ed25519").apply {
            initSign(keys.private)
            update(input.toByteArray())
        }.sign()
        return "$input.${b64(signature)}"
    }

    private fun json(exchange: HttpExchange, body: JSONObject, status: Int = 200) {
        val bytes = body.toString().toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    override fun close() = http.stop(0)
}

/**
 * A pasejo server in a temporary directory, signing people in through
 * `provider`, with an app sign-in that redirects to the app. `extra` is
 * appended to its configuration, for sections such as `[passkeys]`.
 */
class LocalServer(binary: File, provider: OidcProvider, extra: String = "") : AutoCloseable {
    private val dir = Files.createTempDirectory("pasejo-server").toFile()
    private val process: Process
    val url: String

    init {
        val key = ProcessBuilder(binary.path, "keygen").start().run {
            val text = inputStream.bufferedReader().readText().trim()
            check(waitFor() == 0) { "keygen failed" }
            text
        }
        File(dir, "master.key").writeText(key)
        val port = ServerSocket(0).use { it.localPort }
        url = "http://127.0.0.1:$port"
        File(dir, "pasejo-server.toml").writeText(
            """
            listen = "127.0.0.1:$port"
            public_url = "$url"
            database_url = "sqlite://${File(dir, "pasejo.db").path}?mode=rwc"
            master_key_file = "${File(dir, "master.key").path}"

            [oidc]
            issuer = "${provider.issuer}"
            client_id = "pasejo"

            [apps]
            redirect_uris = ["${MainActivity.REDIRECT}"]
            """.trimIndent() + "\n" + extra,
        )
        process = ProcessBuilder(binary.path, "--config", File(dir, "pasejo-server.toml").path, "serve")
            .redirectErrorStream(true)
            .redirectOutput(File(dir, "server.log"))
            .start()
        val deadline = System.currentTimeMillis() + 30_000
        while (runCatching { request("$url/readyz").status }.getOrNull() != 200) {
            check(process.isAlive) { "the server exited: ${log()}" }
            check(System.currentTimeMillis() < deadline) { "the server did not become ready" }
            Thread.sleep(100)
        }
    }

    fun log(): String = File(dir, "server.log").readText()

    /**
     * Follows a sign-in link through the provider to the server's callback
     * and returns the callback's answer: a page for a computer's sign-in,
     * a redirect to the app for the app's.
     */
    fun followToCallback(link: String): Reply {
        val first = request(link)
        val provider = first.location ?: return first
        val callback = requireNotNull(request(provider).location) { "the provider did not redirect" }
        return request(callback)
    }

    /** A phone holding `identity`, signed in as `subject` and enrolled in `org`, waiting for approval; it reaches the server at `address`. */
    fun enrolled(
        provider: OidcProvider,
        subject: String,
        org: String,
        genesis: String,
        identity: DecryptionIdentity = pqIdentity(),
        address: String = url,
    ): Phone {
        val device = Device.create(address, "$subject's phone", softwareSigner(), identity, emptyList())
        check(device.connect(null).signsIn) { "the server does not sign in at its identity provider" }
        provider.subject = subject
        device.finishSignIn(requireNotNull(followToCallback(device.startSignIn(MainActivity.REDIRECT)).location))
        device.join(org, genesis)
        return Phone(device, identity)
    }

    override fun close() {
        process.destroy()
        process.waitFor(10, TimeUnit.SECONDS)
        dir.deleteRecursively()
    }
}

/**
 * Stands between a phone and `server`, as a server that lies would. It
 * passes every request on unchanged, and the answer to the list of
 * enrollments through [rewrite]. It can also lose the answer to a founding.
 */
class TamperingProxy(private val server: LocalServer) : AutoCloseable {
    private val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val url = "http://127.0.0.1:${http.address.port}"

    /** What becomes of the listed enrollments. */
    @Volatile
    var rewrite: (JSONArray) -> Unit = {}

    /** The status the server gave each request that founds an organization, in order. */
    val foundings = CopyOnWriteArrayList<Int>()

    /** Whether the answer to the next founding is lost on its way to the phone. */
    @Volatile
    var dropFounding = false

    /** Runs once the server answered a founding, before the phone learns of it. */
    @Volatile
    var founded: () -> Unit = {}

    init {
        http.createContext("/", ::forward)
        http.executor = Executors.newCachedThreadPool()
        http.start()
    }

    private fun forward(exchange: HttpExchange) = exchange.use {
        val connection = URI("${server.url}${exchange.requestURI}").toURL().openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.requestMethod = exchange.requestMethod
        for ((name, values) in exchange.requestHeaders) {
            if (name.lowercase() !in HOP_HEADERS) values.forEach { connection.addRequestProperty(name, it) }
        }
        val sent = exchange.requestBody.readBytes()
        if (sent.isNotEmpty()) {
            connection.doOutput = true
            connection.outputStream.use { it.write(sent) }
        }
        val status = connection.responseCode
        var body = (if (status >= 400) connection.errorStream else connection.inputStream)?.use { it.readBytes() } ?: ByteArray(0)
        if (exchange.requestMethod == "POST" && exchange.requestURI.path == "/v1/orgs") {
            foundings += status
            founded()
            if (dropFounding) {
                dropFounding = false
                // Closing the exchange without an answer ends the connection.
                return@use
            }
        }
        if (status == 200 && exchange.requestMethod == "GET" && exchange.requestURI.path.endsWith("/enrollments")) {
            val answer = JSONObject(body.decodeToString())
            rewrite(answer.getJSONArray("enrollments"))
            body = answer.toString().toByteArray()
        }
        for ((name, values) in connection.headerFields) {
            if (name != null && name.lowercase() !in HOP_HEADERS) values.forEach { exchange.responseHeaders.add(name, it) }
        }
        exchange.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
        if (body.isNotEmpty()) exchange.responseBody.write(body)
    }

    override fun close() = http.stop(0)

    private companion object {
        /** Headers that belong to one connection, or to a body of another length. */
        val HOP_HEADERS = setOf("host", "connection", "content-length", "transfer-encoding", "accept-encoding")
    }
}

/** A phone's device and the identity that opens its store keys. */
class Phone(val device: Device, val identity: DecryptionIdentity)

/**
 * An installation of the command line in a temporary directory, with an
 * age identity of its own over `seed`, standing for a person's computer.
 * One that works on store files alone needs no server.
 */
class CommandLine(
    private val binary: File,
    private val server: LocalServer? = null,
    private val provider: OidcProvider? = null,
    seed: ByteArray = random(32),
) : AutoCloseable {
    private val dir = Files.createTempDirectory("pasejo-cli").toFile()

    init {
        val identity = File(dir, "identity")
        identity.writeText(ageIdentity(seed) + "\n")
        ok("identity", "add", "--global", "--file", identity.path)
    }

    private fun command(args: List<String>): ProcessBuilder = ProcessBuilder(listOf(binary.path) + args).directory(dir).apply {
        val env = environment()
        env["PASEJO_CONFIG"] = File(dir, "config.toml").path
        env["PASEJO_DATA_DIR"] = File(dir, "data").path
        env["PASEJO_POLICY_FILE"] = File(dir, "policy.toml").path
        env["HOME"] = dir.path
        env["XDG_CONFIG_HOME"] = File(dir, "xdg-config").path
        env["XDG_DATA_HOME"] = File(dir, "xdg-data").path
        env["XDG_RUNTIME_DIR"] = dir.path
        env["LANG"] = "en"
        env["LC_ALL"] = "en"
        env["EDITOR"] = "false"
        env["VISUAL"] = ""
        env.remove("LANGUAGE")
        env.remove("PASEJO_DEFAULT_STORE")
    }

    /** Runs a command that must succeed with `input` on its standard input, and returns its standard output. */
    fun ok(vararg args: String, input: String = ""): String {
        val process = command(args.toList()).start()
        process.outputStream.use { it.write(input.toByteArray()) }
        val stderr = Executors.newSingleThreadExecutor().submit<String> { process.errorStream.bufferedReader().readText() }
        val stdout = process.inputStream.bufferedReader().readText()
        check(process.waitFor(120, TimeUnit.SECONDS)) { "pasejo ${args.toList()} hung" }
        val errors = stderr.get()
        check(process.exitValue() == 0) { "pasejo ${args.toList()} failed:\n$stdout$errors" }
        return stdout + errors
    }

    /** Creates a store file encrypted to `recipient`, with what `fill` adds through commands on the store named to it, and returns its bytes. */
    fun storeFile(name: String, recipient: String, fill: CommandLine.(String) -> Unit): ByteArray {
        val file = File(dir, "$name.age")
        ok("store", "add", "--name", name, "--path", file.path)
        ok("recipient", "add", "--store", name, "--name", "Pixel", "--public-key", recipient)
        fill(name)
        return file.readBytes()
    }

    /** Signs in through the device grant, approving it in the browser as `subject`. */
    fun login(subject: String) {
        val server = requireNotNull(server) { "no server" }
        val provider = requireNotNull(provider) { "no provider" }
        val process = command(listOf("server", "login", server.url, "--label", subject)).redirectErrorStream(true).start()
        process.outputStream.close()
        val reader = process.inputStream.bufferedReader()
        val transcript = StringBuilder()
        val link = generateSequence { reader.readLine() }
            .onEach { transcript.appendLine(it) }
            .firstNotNullOfOrNull { Regex("Open (\\S+) in a browser").find(it)?.groupValues?.get(1) }
            ?: error("no sign-in link:\n$transcript")
        provider.subject = subject
        val page = server.followToCallback(link)
        check(page.status == 200) { "the sign-in page answered ${page.status}: ${page.body}" }
        val approval = requireNotNull(Regex("name=\"approval\" value=\"([^\"]+)\"").find(page.body)) { page.body }.groupValues[1]
        check(request("${server.url}/auth/verify/approve", mapOf("approval" to approval, "decision" to "approve")).status == 200)
        val rest = reader.readText()
        check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "sign-in failed:\n$transcript$rest" }
    }

    /** Creates an organization and returns its identifier and the hash of its first log entry, which a phone joins with. */
    fun createOrg(name: String): Pair<String, String> {
        val text = ok("org", "create", name)
        val id = requireNotNull(Regex("with identifier (\\S+) and fingerprint").find(text)) { text }.groupValues[1]
        val genesis = requireNotNull(Regex("genesis = \"([^\"]+)\"").find(File(dir, "config.toml").readText())).groupValues[1]
        return id to genesis
    }

    /** Lets the enrolled `phone` into the organization, as an admin does. */
    fun approve(phone: Phone) {
        ok("org", "approve", phone.device.deviceId(), "--fingerprint", phone.device.fingerprint())
        ok("org", "actions", "--run")
    }

    override fun close() {
        dir.deleteRecursively()
    }

    companion object {
        private const val CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"

        /** age's post-quantum identity over a 32-byte X-Wing seed; `age-secret-key-` is the classic X25519 one. */
        const val POST_QUANTUM_IDENTITY = "age-secret-key-pq-"
        private val GENERATOR = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)

        private fun polymod(values: List<Int>): Int {
            var checksum = 1
            for (value in values) {
                val top = checksum ushr 25
                checksum = ((checksum and 0x1ffffff) shl 5) xor value
                for (i in 0 until 5) if ((top shr i) and 1 == 1) checksum = checksum xor GENERATOR[i]
            }
            return checksum
        }

        /** The age identity of `secret`: Bech32 with the human-readable part `hrp`, upper case. */
        fun ageIdentity(secret: ByteArray, hrp: String = POST_QUANTUM_IDENTITY): String {
            val data = mutableListOf<Int>()
            var buffer = 0
            var bits = 0
            for (byte in secret) {
                buffer = (buffer shl 8) or (byte.toInt() and 0xff)
                bits += 8
                while (bits >= 5) {
                    bits -= 5
                    data += (buffer shr bits) and 31
                }
            }
            if (bits > 0) data += (buffer shl (5 - bits)) and 31
            val expanded = hrp.map { it.code shr 5 } + 0 + hrp.map { it.code and 31 }
            val mod = polymod(expanded + data + List(6) { 0 }) xor 1
            val checksum = (0 until 6).map { (mod shr (5 * (5 - it))) and 31 }
            return (hrp + "1" + (data + checksum).map { CHARSET[it] }.joinToString("")).uppercase()
        }
    }
}

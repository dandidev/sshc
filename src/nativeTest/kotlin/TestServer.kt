@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import kotlinx.cinterop.*
import libssh.*
import platform.posix.*

private const val LOCALHOST = "127.0.0.1"
private const val DEFAULT_SOURCE = "127.0.0.1"
private const val ANY_PORT = 0
private const val FIRST_TEST_PORT = 20000
private const val TEST_PORT_RANGE = 10000
private const val MAX_LOGIN_ATTEMPTS_TRIED = 100
private const val PRIVATE_FILE_MODE = 0x180u // 0600

/** The server binary under test, which the functionalTest Gradle task provides. */
val SERVER_BINARY: String
    get() = getenv("SSHC_BINARY")?.toKString() ?: error("SSHC_BINARY isn't set: run the functionalTest task")

/**
 * The real server binary on a free port, with temporary keys.
 *
 * It keeps functional tests free of setup details, and cleans up after them through [withServer].
 */
class TestServer {
    private val directory = temporaryDirectory()
    private val hostKey = generateKey()
    private val clientKey = generateKey()
    private val process: TestProcess
    private val clients = mutableListOf<TestClient>()
    private val sockets = mutableListOf<Int>()
    private var stopped = false

    val port = findFreePort()
    val hostKeyPath = "$directory/hostkey"
    val clientKeyPath = "$directory/clientkey"
    val knownHostsPath = "$directory/known_hosts"

    init {
        exportPrivateKey(hostKey, hostKeyPath)
        exportPrivateKey(clientKey, clientKeyPath)
        writeKnownHosts()
        process = TestProcess(listOf(SERVER_BINARY, port.toString(), hostKeyPath))
        process.awaitOutput("Listening on")
    }

    val isRunning: Boolean get() = process.isRunning

    fun connect(user: String, source: String = DEFAULT_SOURCE, askForPty: Boolean = false): TestClient =
        TestClient(port, user, source, clientKey, hostKey, askForPty).also { clients += it }

    /** Keeps asking whether the client key would do, until the server stops answering. */
    fun tryLoginsUntilRefused() = memScoped {
        val session = ssh_new() ?: error("ssh_new failed")
        ssh_options_set(session, ssh_options_e.SSH_OPTIONS_HOST, LOCALHOST.cstr.ptr)
        ssh_options_set(session, ssh_options_e.SSH_OPTIONS_PORT, alloc<IntVar> { value = port }.ptr)
        ssh_options_set(session, ssh_options_e.SSH_OPTIONS_USER, "guesser".cstr.ptr)
        check(ssh_connect(session) == SSH_OK) { "connect failed" }
        val publicKey = alloc<ssh_keyVar>()
        check(ssh_pki_export_privkey_to_pubkey(clientKey, publicKey.ptr) == SSH_OK) { "key export failed" }
        var attempts = 0
        while (ssh_userauth_try_publickey(session, null, publicKey.value) == SSH_AUTH_SUCCESS.toInt()) {
            check(++attempts <= MAX_LOGIN_ATTEMPTS_TRIED) { "the server never stopped answering" }
        }
        ssh_key_free(publicKey.value)
        ssh_free(session)
    }

    /** A TCP connection that never says anything, from [source]. */
    fun openSilentConnection(source: String): Int {
        val fd = newSocket(source)
        memScoped {
            val address = addressOf(LOCALHOST, port)
            check(connect(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0) { "connect failed" }
        }
        sockets += fd
        return fd
    }

    fun awaitLog(text: String): String = process.awaitOutput(text)

    /** Closes the server's stdout from the reading side. */
    fun closeLog() = process.closeOutput()

    /** Sends [signalNumber] and returns the exit code. */
    fun stop(signalNumber: Int = SIGTERM): Int {
        stopped = true
        process.signal(signalNumber)
        return process.awaitExit()
    }

    fun close() {
        val survived = stopped || process.isRunning
        clients.forEach { it.close() }
        sockets.forEach { close(it) }
        if (process.isRunning) stop(SIGKILL)
        ssh_key_free(hostKey)
        ssh_key_free(clientKey)
        listOf(hostKeyPath, clientKeyPath, knownHostsPath).forEach { unlink(it) }
        rmdir(directory)
        check(survived) { "the server died during the test, its output: ${process.outputSoFar}" }
    }

    private fun writeKnownHosts() = memScoped {
        val encoded = alloc<CPointerVar<ByteVar>>()
        check(ssh_pki_export_pubkey_base64(hostKey, encoded.ptr) == SSH_OK) { "key export failed" }
        val file = fopen(knownHostsPath, "w") ?: error("can't write $knownHostsPath")
        fputs("[$LOCALHOST]:$port ssh-ed25519 ${encoded.value!!.toKString()}\n", file)
        fclose(file)
        ssh_string_free_char(encoded.value)
    }
}

/** Runs [test] against a fresh server, and always cleans up. */
fun withServer(test: (TestServer) -> Unit) {
    val server = TestServer()
    try {
        test(server)
    } finally {
        server.close()
    }
}

private fun temporaryDirectory(): String = memScoped {
    mkdtemp("/tmp/sshc-test-XXXXXX".cstr.ptr)?.toKString() ?: error("mkdtemp failed")
}

private fun generateKey(): ssh_key = memScoped {
    val key = alloc<ssh_keyVar>()
    check(ssh_pki_generate_key(SSH_KEYTYPE_ED25519, null, key.ptr) == SSH_OK) { "key generation failed" }
    key.value!!
}

private fun exportPrivateKey(key: ssh_key, path: String) {
    check(ssh_pki_export_privkey_file(key, null, null, null, path) == SSH_OK) { "key export failed" }
    chmod(path, PRIVATE_FILE_MODE) // libssh leaves it readable to all, and OpenSSH refuses such a key
}

private fun MemScope.addressOf(ip: String, port: Int): sockaddr_in = alloc {
    sin_family = AF_INET.convert()
    sin_addr.s_addr = ip.split('.').foldRight(0u) { octet, bytes -> (bytes shl 8) or octet.toUInt() } // little-endian
    sin_port = posix_htons(port.convert()).convert()
}

// Bound to source, so that the server sees that address as the peer.
private fun newSocket(source: String): Int = memScoped {
    val fd = socket(AF_INET, SOCK_STREAM, 0)
    val address = addressOf(source, ANY_PORT)
    check(bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0) { "bind failed" }
    fd
}

private var nextPort = FIRST_TEST_PORT + getpid() % TEST_PORT_RANGE

// Below the range the kernel picks client ports from: a client socket could take the port otherwise.
private fun findFreePort(): Int = memScoped {
    repeat(TEST_PORT_RANGE) {
        val port = FIRST_TEST_PORT + (nextPort++ - FIRST_TEST_PORT) % TEST_PORT_RANGE
        val fd = socket(AF_INET, SOCK_STREAM, 0)
        val free = bind(fd, addressOf(LOCALHOST, port).ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0
        close(fd)
        if (free) return@memScoped port
    }
    error("no free test port")
}

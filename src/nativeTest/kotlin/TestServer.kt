@file:OptIn(ExperimentalForeignApi::class)

package io.github.dandidev.sshc

import kotlinx.cinterop.*
import libssh.*
import platform.posix.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private const val LOCALHOST = "127.0.0.1"
private const val DEFAULT_SOURCE = "127.0.0.1"
private const val ANY_PORT = 0
private const val BANNER_TIMEOUT_MS = 5000
private const val FIRST_TEST_PORT = 20000
private const val TEST_PORT_RANGE = 10000
private const val MAX_LOGIN_ATTEMPTS_TRIED = 100
private const val MAX_CONNECTIONS_TO_STALL_LOG = 20_000
private const val PRIVATE_FILE_MODE = 0x180u // 0600
private const val GUESSER = "guesser"

/** The server binary under test, which the functionalTest Gradle task provides. */
val SERVER_BINARY: String
    get() = getenv("SSHC_BINARY")?.toKString() ?: error("SSHC_BINARY isn't set: run the functionalTest task")

/** The binary of a node, which the functionalTest Gradle task provides. */
val NODE_BINARY: String
    get() = getenv("SSHC_NODE_BINARY")?.toKString() ?: error("SSHC_NODE_BINARY isn't set: run the functionalTest task")

/** The two config files that a node is started with. */
class NodeFiles(val clusterConfig: String, val nodeConfig: String)

/** How long a server gets to finish starting, when a test has no event to wait for. */
val RAMP_UP = 2.seconds

/**
 * The real server binary on a free port, with temporary keys.
 *
 * It keeps functional tests free of setup details, and cleans up after them through [withServer]. Each
 * user name logs in with a key of its own, as each person has their own: the server takes the same key
 * for the same person, and a new login with it closes the old one. With [nodeFiles] it is a node, of the node binary, of a cluster.
 */
class TestServer(maxConnections: Int? = null, nodeFiles: NodeFiles? = null) {
    private val directory = temporaryDirectory()
    private val hostKey = generateKey()
    private val clientKeys = mutableMapOf<String, ssh_key>()
    private val clientKeyPaths = mutableMapOf<String, String>()
    private val process: TestProcess
    private val clients = mutableListOf<TestClient>()
    private val sockets = mutableListOf<Int>()
    private var isStopped = false

    val port = findFreePort()
    val hostKeyPath = "$directory/hostkey"
    val knownHostsPath = "$directory/known_hosts"

    init {
        exportPrivateKey(hostKey, hostKeyPath)
        writeKnownHosts()
        val program = if (nodeFiles == null) listOf(SERVER_BINARY) else listOf(NODE_BINARY)
        val config = nodeFiles?.let { listOf("--cluster-config", it.clusterConfig, "--node-config", it.nodeConfig) }.orEmpty()
        process = TestProcess(program + listOf(port.toString(), hostKeyPath, (maxConnections ?: DEFAULT_MAX_CONNECTIONS).toString()) + config)
        // The SSH server's own line: in a cluster the node says "listening on" for its link first, before SSH listens.
        process.awaitOutput("listening on :")
    }

    val isRunning: Boolean get() = process.isRunning

    /** What the server has logged so far. */
    val logSoFar: String get() = process.outputSoFar

    /** The server's process ID. */
    val pid: Int get() = process.processId

    /** How much memory the server holds right now, in KiB. */
    val residentMemoryKib: Long get() = process.residentMemoryKib

    /** The key [user] logs in with, the same each time. */
    fun clientKeyOf(user: String): ssh_key = clientKeys.getOrPut(user) { generateKey() }

    /** The file that holds [user]'s key, for OpenSSH. */
    fun clientKeyPathOf(user: String): String = clientKeyPaths.getOrPut(user) {
        "$directory/clientkey-${clientKeyPaths.size}".also { exportPrivateKey(clientKeyOf(user), it) }
    }

    fun connect(user: String, source: String = DEFAULT_SOURCE): TestClient =
        newClient(user, source).also {
            it.login()
            clients += it
        }

    /** A client that logs in as [user] with a key of its own each time, as another person with the same name would. */
    fun connectWithNewKey(user: String, source: String = DEFAULT_SOURCE): TestClient =
        TestClient(port, user, source, generateKey(), hostKey).also {
            it.login()
            clients += it
        }

    /** A client that asks for a pty during its login, as OpenSSH does without `-T`. */
    fun connectAskingForPty(user: String): TestClient =
        newClient(user, DEFAULT_SOURCE).also {
            it.loginAskingForPty()
            clients += it
        }

    /** A client that has done the key exchange, and is in the middle of its login until [TestClient.login]. */
    fun connectWithoutLogin(user: String, source: String): TestClient =
        newClient(user, source).also { clients += it }

    /**
     * Carries on with a real login as [user] on [fd], a connection so far silent, to show the server hasn't given up
     * on it. Two logins at once need two names, as a key is in the club once.
     */
    fun loginOver(fd: Int, user: String = "survivor"): TestClient {
        sockets.remove(fd) // the client owns it from here on
        return newClient(user, DEFAULT_SOURCE, existingSocket = fd).also {
            it.login()
            clients += it
        }
    }

    /** Waits until the server has taken up the connection [fd]: its first act is to send its banner. */
    fun awaitBanner(fd: Int) = memScoped {
        val ready = alloc<pollfd> {
            this.fd = fd
            events = POLLIN.toShort()
        }
        check(poll(ready.ptr, 1u, BANNER_TIMEOUT_MS) == 1) { "no banner from the server" }
    }

    /** Sends [text] over the connection [fd] as it is, outside the SSH protocol. */
    fun sendRaw(fd: Int, text: String) {
        val bytes = text.encodeToByteArray()
        check(bytes.usePinned { write(fd, it.addressOf(0), bytes.size.convert()) } == bytes.size.toLong()) { "write failed" }
    }

    /** Waits until the server closes the connection [fd]. */
    fun awaitHangUp(fd: Int) = io.github.dandidev.sshc.awaitHangUp(fd) // the plain name would call this member

    /** Ends the connection [fd] with a normal close. */
    fun closeConnection(fd: Int) {
        close(fd)
        sockets.remove(fd)
    }

    /** Ends the connection [fd] with a reset instead of a normal close. */
    fun resetConnection(fd: Int) = memScoped {
        val noLinger = alloc<linger> {
            l_onoff = 1
            l_linger = 0
        }
        setsockopt(fd, SOL_SOCKET, SO_LINGER, noLinger.ptr, sizeOf<linger>().convert())
        close(fd)
        sockets.remove(fd)
    }

    /** Keeps asking whether a client key would do, until the server stops answering; returns the client's address. */
    fun tryLoginsUntilRefused(): String = memScoped {
        val session = ssh_new() ?: error("ssh_new failed")
        ssh_options_set(session, ssh_options_e.SSH_OPTIONS_HOST, LOCALHOST.cstr.ptr)
        ssh_options_set(session, ssh_options_e.SSH_OPTIONS_PORT, alloc<IntVar> { value = port }.ptr)
        ssh_options_set(session, ssh_options_e.SSH_OPTIONS_USER, GUESSER.cstr.ptr)
        check(ssh_connect(session) == SSH_OK) { "connect failed" }
        val address = localAddressOf(ssh_get_fd(session))
        val publicKey = alloc<ssh_keyVar>()
        check(ssh_pki_export_privkey_to_pubkey(clientKeyOf(GUESSER), publicKey.ptr) == SSH_OK) { "key export failed" }
        var attempts = 0
        while (ssh_userauth_try_publickey(session, null, publicKey.value) == SSH_AUTH_SUCCESS.toInt()) {
            check(++attempts <= MAX_LOGIN_ATTEMPTS_TRIED) { "the server never stopped answering" }
        }
        ssh_key_free(publicKey.value)
        ssh_free(session)
        address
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

    /** Like [awaitLog], for a line that comes only after the server has worked through a lot, and waits up to [timeout] for it. */
    fun awaitLog(text: String, timeout: Duration): String = process.awaitOutput(text, timeout)

    /** Closes the server's stdout from the reading side. */
    fun closeLog() = process.closeOutput()

    /**
     * Stops reading the log and makes the server write it, with connections from [source], until a thread of
     * the server is blocked on the full pipe. From here on the log can't be read, so don't call [awaitLog].
     */
    fun stallLog(source: String) {
        process.stallOutput()
        var connections = 0
        while (!process.isBlockedWritingOutput) {
            check(++connections <= MAX_CONNECTIONS_TO_STALL_LOG) { "the log never stalled" }
            makeLogLine(source)
        }
    }

    /** Makes the server log one more line: past the limit on connection attempts, each one is a refusal. */
    fun makeLogLine(source: String) = resetConnection(openSilentConnection(source))

    /** Gives the server [duration] to finish starting: the test isn't about the moments right after startup. */
    fun waitForRampUp(duration: Duration = RAMP_UP) {
        usleep(duration.inWholeMicroseconds.toUInt())
    }

    /** Sends [signalNumber] and returns the exit code. */
    /** Waits for the server to end by itself and returns its exit code. */
    fun awaitExit(timeout: Duration): Int {
        isStopped = true
        return process.awaitExit(timeout)
    }

    fun stop(signalNumber: Int = SIGTERM): Int {
        isStopped = true
        process.signal(signalNumber)
        return process.awaitExit()
    }

    fun close() {
        val survived = isStopped || process.isRunning
        clients.forEach { it.close() }
        sockets.forEach { close(it) }
        if (process.isRunning) stop(SIGKILL)
        ssh_key_free(hostKey)
        clientKeys.values.forEach { ssh_key_free(it) }
        (listOf(hostKeyPath, knownHostsPath) + clientKeyPaths.values).forEach { unlink(it) }
        rmdir(directory)
        check(survived) { "the server died during the test, its output: ${process.outputSoFar}" }
    }

    private fun newClient(user: String, source: String, existingSocket: Int? = null) =
        TestClient(port, user, source, clientKeyOf(user), hostKey, existingSocket)

    private fun writeKnownHosts() = memScoped {
        val encoded = alloc<CPointerVar<ByteVar>>()
        check(ssh_pki_export_pubkey_base64(hostKey, encoded.ptr) == SSH_OK) { "key export failed" }
        val file = fopen(knownHostsPath, "w") ?: error("can't write $knownHostsPath")
        fputs("[$LOCALHOST]:$port ssh-ed25519 ${encoded.value!!.toKString()}\n", file)
        fclose(file)
        ssh_string_free_char(encoded.value)
    }
}

/**
 * Runs [test] against a fresh server, limited to [maxConnections] if given, and always cleans up.
 */
fun withServer(maxConnections: Int? = null, test: (TestServer) -> Unit) {
    val server = TestServer(maxConnections)
    try {
        test(server)
    } finally {
        server.close()
    }
}

private fun temporaryDirectory(): String = memScoped {
    mkdtemp("/tmp/sshc-test-XXXXXX".cstr.ptr)?.toKString() ?: error("mkdtemp failed")
}

/** A new ed25519 key, as a person makes with `ssh-keygen`; the caller frees it. */
internal fun generateKey(): ssh_key = memScoped {
    val key = alloc<ssh_keyVar>()
    check(ssh_pki_generate_key(SSH_KEYTYPE_ED25519, null, key.ptr) == SSH_OK) { "key generation failed" }
    key.value!!
}

/** Writes the private [key] to [path], readable by its owner only, as a host key file. */
internal fun exportPrivateKey(key: ssh_key, path: String) {
    check(ssh_pki_export_privkey_file(key, null, null, null, path) == SSH_OK) { "key export failed" }
    chmod(path, PRIVATE_FILE_MODE) // libssh leaves it readable to all, and OpenSSH refuses such a key
}

private fun MemScope.addressOf(ip: String, port: Int): sockaddr_in = alloc {
    sin_family = AF_INET.convert()
    sin_addr.s_addr = ip.split('.').foldRight(0u) { octet, bytes -> (bytes shl 8) or octet.toUInt() } // little-endian
    sin_port = posix_htons(port.convert()).convert()
}

/** Returns the `ip:port` of this side of the socket [fd], as the server logs it for the client. */
internal fun localAddressOf(fd: Int): String = memScoped {
    val address = alloc<sockaddr_in>()
    val length = alloc<socklen_tVar> { value = sizeOf<sockaddr_in>().convert() }
    check(getsockname(fd, address.ptr.reinterpret(), length.ptr) == 0) { "getsockname failed" }
    val bytes = address.sin_addr.s_addr // little-endian, as in addressOf
    val ip = (0..3).joinToString(".") { ((bytes shr (8 * it)) and 0xffu).toString() }
    "$ip:${posix_htons(address.sin_port.toShort()).toUShort()}" // htons swaps the bytes back, as ntohs would
}

// Bound to source, so that the server sees that address as the peer.
private fun newSocket(source: String): Int = memScoped {
    val fd = socket(AF_INET, SOCK_STREAM, 0)
    val address = addressOf(source, ANY_PORT)
    check(bind(fd, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0) { "bind failed" }
    fd
}

private var nextPort = FIRST_TEST_PORT + getpid() % TEST_PORT_RANGE

/** Returns a port on loopback that is free now, each call another, for a server a test is about to start. */
// Below the range the kernel picks client ports from: a client socket could take the port otherwise.
internal fun findFreePort(): Int = memScoped {
    repeat(TEST_PORT_RANGE) {
        val port = FIRST_TEST_PORT + (nextPort++ - FIRST_TEST_PORT) % TEST_PORT_RANGE
        val fd = socket(AF_INET, SOCK_STREAM, 0)
        val free = bind(fd, addressOf(LOCALHOST, port).ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0
        close(fd)
        if (free) return@memScoped port
    }
    error("no free test port")
}

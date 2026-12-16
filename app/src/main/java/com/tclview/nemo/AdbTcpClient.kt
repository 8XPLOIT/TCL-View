package com.tclview.nemo

import android.content.Context
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher

class AdbTcpClient(private val context: Context) {

    companion object {
        private const val CMD_AUTH = 0x48545541
        private const val CMD_CNXN = 0x4e584e43
        private const val CMD_OPEN = 0x4e45504f
        private const val CMD_OKAY = 0x59414b4f
        private const val CMD_CLSE = 0x45534c43
        private const val CMD_WRTE = 0x45545257

        private const val AUTH_TYPE_TOKEN = 1
        private const val AUTH_TYPE_SIGNATURE = 2
        private const val AUTH_TYPE_RSAPUBLICKEY = 3

        private const val ADB_VERSION = 0x01000001
        private const val MAX_PAYLOAD = 262144

        private val SHA1_DIGEST_PREFIX = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
        )
    }

    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: OutputStream? = null
    private val localIdGenerator = AtomicInteger(1)
    private val writeLock = Any()
    private val channels = ConcurrentHashMap<Int, ChannelHandler>()

    @Volatile
    var isConnected = false
        private set

    fun connect(host: String, port: Int, onStatus: (String) -> Unit): Boolean {
        try {
            val s = Socket()
            s.tcpNoDelay = true
            s.receiveBufferSize = 512 * 1024
            s.sendBufferSize = 128 * 1024
            s.connect(InetSocketAddress(host, port), 5000)
            socket = s
            input = DataInputStream(s.getInputStream())
            output = s.getOutputStream()

            val keyPair = loadOrCreateKeyPair()
            var sentSignature = false

            sendPacket(CMD_CNXN, ADB_VERSION, MAX_PAYLOAD, "host::\u0000".toByteArray())

            while (true) {
                val packet = readPacket() ?: return false
                when (packet.command) {
                    CMD_AUTH -> {
                        if (packet.arg0 == AUTH_TYPE_TOKEN) {
                            if (!sentSignature) {
                                val sig = signToken(keyPair, packet.payload)
                                sendPacket(CMD_AUTH, AUTH_TYPE_SIGNATURE, 0, sig)
                                sentSignature = true
                            } else {
                                onStatus("Setujui popup Debugging USB di layar TCL TV...")
                                val pubKeyBytes = encodeAdbPublicKey(keyPair.public as RSAPublicKey)
                                sendPacket(CMD_AUTH, AUTH_TYPE_RSAPUBLICKEY, 0, pubKeyBytes)
                            }
                        }
                    }
                    CMD_CNXN -> {
                        isConnected = true
                        onStatus("Real-time Mirroring (1024x576)")
                        startPacketMuxLoop()
                        return true
                    }
                }
            }
        } catch (e: Exception) {
            close()
            onStatus("Gagal terhubung: ${e.message}")
            return false
        }
    }

    private fun startPacketMuxLoop() {
        val readerThread = Thread {
            try {
                while (isConnected) {
                    val packet = readPacket() ?: break
                    val localId = packet.arg1
                    val remoteId = packet.arg0
                    when (packet.command) {
                        CMD_WRTE -> {
                            sendPacket(CMD_OKAY, localId, remoteId, ByteArray(0))
                            if (packet.payload.isNotEmpty()) {
                                channels[localId]?.onData(packet.payload)
                            }
                        }
                        CMD_CLSE -> {
                            sendPacket(CMD_CLSE, localId, remoteId, ByteArray(0))
                            channels.remove(localId)?.onClose()
                        }
                        CMD_OKAY -> {
                        }
                    }
                }
            } catch (_: Exception) {
                if (isConnected) {
                    close()
                }
            } finally {
                val remaining = channels.values.toList()
                channels.clear()
                remaining.forEach { it.onClose() }
            }
        }
        readerThread.name = "AdbMuxReader"
        readerThread.priority = Thread.MAX_PRIORITY
        readerThread.isDaemon = true
        readerThread.start()
    }

    fun executeShellCommand(command: String) {
        if (!isConnected) return
        val localId = localIdGenerator.getAndIncrement()
        val dest = "shell:$command\u0000".toByteArray(Charsets.UTF_8)
        sendPacket(CMD_OPEN, localId, 0, dest)
    }

    fun executeShellCommandWithOutput(command: String, timeoutSec: Long = 3): String {
        val raw = runBufferedService("shell:$command", timeoutSec) ?: return ""
        return raw.toString(Charsets.UTF_8)
    }

    fun captureScreenPng(): ByteArray? {
        if (!isConnected) return null
        val execResult = runBufferedService("exec:screencap -p", 6)
        if (execResult != null && execResult.size > 16) {
            return execResult
        }
        val shellResult = runBufferedService("shell:screencap -p", 6)
        if (shellResult != null && shellResult.size > 16) {
            return shellResult
        }
        return null
    }

    private fun runBufferedService(service: String, timeoutSec: Long = 6): ByteArray? {
        if (!isConnected) return null
        val localId = localIdGenerator.getAndIncrement()
        val buffer = ByteArrayOutputStream()
        val latch = CountDownLatch(1)

        channels[localId] = object : ChannelHandler {
            override fun onData(bytes: ByteArray) {
                synchronized(buffer) {
                    buffer.write(bytes)
                }
            }

            override fun onClose() {
                latch.countDown()
            }
        }

        sendPacket(CMD_OPEN, localId, 0, "$service\u0000".toByteArray(Charsets.UTF_8))
        latch.await(timeoutSec, TimeUnit.SECONDS)
        channels.remove(localId)

        return synchronized(buffer) {
            buffer.toByteArray()
        }
    }

    fun streamScreenH264(onNalChunk: (ByteArray) -> Unit, onError: (String) -> Unit) {
        if (!isConnected) return

        try {
            // Re-open screenrecord seamlessly after Android's 180-second ceiling
            while (isConnected) {
                val streamId = localIdGenerator.getAndIncrement()
                val latch = CountDownLatch(1)

                channels[streamId] = object : ChannelHandler {
                    override fun onData(bytes: ByteArray) {
                        onNalChunk(bytes)
                    }

                    override fun onClose() {
                        latch.countDown()
                    }
                }

                val cmd =
                    "shell:screenrecord --bit-rate 2200000 --size 1024x576 --time-limit 180 --output-format=h264 -\u0000"
                sendPacket(CMD_OPEN, streamId, 0, cmd.toByteArray(Charsets.UTF_8))

                latch.await(185, TimeUnit.SECONDS)
                channels.remove(streamId)
                if (!isConnected) break
            }
        } catch (e: Exception) {
            if (isConnected) {
                onError("Aliran layar terputus: ${e.message}")
            }
        }
    }

    fun close() {
        isConnected = false
        val remaining = channels.values.toList()
        channels.clear()
        remaining.forEach { it.onClose() }
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
    }

    private fun sendPacket(command: Int, arg0: Int, arg1: Int, payload: ByteArray) {
        synchronized(writeLock) {
            val out = output ?: return
            var crc = 0
            for (b in payload) {
                crc += (b.toInt() and 0xFF)
            }
            val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            header.putInt(command)
            header.putInt(arg0)
            header.putInt(arg1)
            header.putInt(payload.size)
            header.putInt(crc)
            header.putInt(command xor -0x1)
            out.write(header.array())
            if (payload.isNotEmpty()) {
                out.write(payload)
            }
            out.flush()
        }
    }

    private fun readPacket(): AdbPacket? {
        val inp = input ?: return null
        val headerBytes = ByteArray(24)
        inp.readFully(headerBytes)
        val buf = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
        val command = buf.int
        val arg0 = buf.int
        val arg1 = buf.int
        val length = buf.int
        buf.int
        buf.int

        val payload = ByteArray(length)
        if (length > 0) {
            inp.readFully(payload)
        }
        return AdbPacket(command, arg0, arg1, payload)
    }

    private fun signToken(keyPair: KeyPair, token: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, keyPair.private)
        val data = SHA1_DIGEST_PREFIX + token
        return cipher.doFinal(data)
    }

    private fun loadOrCreateKeyPair(): KeyPair {
        val privFile = File(context.filesDir, "adb_priv.key")
        val pubFile = File(context.filesDir, "adb_pub.key")
        val kf = KeyFactory.getInstance("RSA")

        if (privFile.exists() && pubFile.exists()) {
            val privSpec = PKCS8EncodedKeySpec(privFile.readBytes())
            val pubSpec = X509EncodedKeySpec(pubFile.readBytes())
            return KeyPair(kf.generatePublic(pubSpec), kf.generatePrivate(privSpec))
        }

        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val pair = kpg.generateKeyPair()
        privFile.writeBytes(pair.private.encoded)
        pubFile.writeBytes(pair.public.encoded)
        return pair
    }

    private fun encodeAdbPublicKey(pubKey: RSAPublicKey): ByteArray {
        val modulus = pubKey.modulus
        val r32 = BigInteger.ZERO.setBit(32)
        val r = BigInteger.ZERO.setBit(2048)
        val rr = r.modPow(BigInteger.valueOf(2), modulus)
        val rem = modulus.remainder(r32)
        val n0inv = rem.modInverse(r32).negate().remainder(r32)

        val buf = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(64)
        buf.putInt(n0inv.toInt())

        var nTemp = modulus
        for (i in 0 until 64) {
            val divRem = nTemp.divideAndRemainder(r32)
            buf.putInt(divRem[1].toInt())
            nTemp = divRem[0]
        }

        var rrTemp = rr
        for (i in 0 until 64) {
            val divRem = rrTemp.divideAndRemainder(r32)
            buf.putInt(divRem[1].toInt())
            rrTemp = divRem[0]
        }

        buf.putInt(pubKey.publicExponent.toInt())
        val base64Key = Base64.encodeToString(buf.array(), Base64.NO_WRAP)
        return "$base64Key nemo@tclview\u0000".toByteArray(Charsets.UTF_8)
    }

    private interface ChannelHandler {
        fun onData(bytes: ByteArray)
        fun onClose()
    }

    private data class AdbPacket(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val payload: ByteArray
    )
}

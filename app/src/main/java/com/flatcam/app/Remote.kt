package com.flatcam.app

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.content.Context
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

object Proto {
    const val FRAME = 1; const val STATE = 2; const val CMD = 3; const val HELLO = 4; const val OK = 5; const val DENY = 6; const val FRAME_META = 7
    const val FRAME_H264_CONFIG = 8; const val FRAME_H264 = 9
    const val FRAME_META_MAGIC = 0x46545231 // FTR1
    const val PORT = 8787; const val BEACON_PORT = 8788
    val BT_UUID: UUID = UUID.fromString("7c1d2f10-5a3e-4b8f-9d11-46696c546172")
    fun write(out: DataOutputStream, type: Int, data: ByteArray) {
        synchronized(out) { out.writeByte(type); out.writeInt(data.size); out.write(data); out.flush() }
    }
    fun read(inp: DataInputStream, maxLen: Int = 6_100_000): Pair<Int, ByteArray> {
        val t = inp.readUnsignedByte(); val n = inp.readInt()
        if (n < 0 || n > maxLen) throw java.io.IOException("bad frame")
        val b = ByteArray(n); inp.readFully(b)
        return Pair(t, b)
    }
}

/** FilTarPro side of the monitor link: accepts one FilTarView over Wi-Fi / hotspot (TCP) or Bluetooth (RFCOMM). */
class RemoteServer(
    private val ctx: Context,
    val pin: String,
    private val onCmd: (String) -> Unit,
    private val onChange: () -> Unit,
    private val onRequestKeyFrame: () -> Unit,
    private val onNetworkCongestion: () -> Unit
) {
    @Volatile private var out: DataOutputStream? = null
    @Volatile private var curSock: Closeable2? = null
    @Volatile var clientDesc: String? = null
    @Volatile private var viaBt = false
    private val sending = AtomicBoolean(false)
    private val exec = Executors.newSingleThreadExecutor()
    // Keep control state off the video task queue and retain only its newest snapshot.
    private val stateExec = Executors.newSingleThreadExecutor()
    private val pendingState = AtomicReference<Pair<DataOutputStream, String>?>(null)
    private val stateDrainScheduled = AtomicBoolean(false)
    @Volatile private var running = false
    private var tcp: ServerSocket? = null
    private var btServer: BluetoothServerSocket? = null
    @Volatile var btOn = false
    @Volatile private var supportsFrameMetadata = false
    @Volatile private var supportsH264 = false
    @Volatile private var latestH264Config: ByteArray? = null
    @Volatile private var awaitingKeyFrame = true
    @Volatile private var clientInetAddress: InetAddress? = null
    @Volatile private var clientUdpPort = 0
    private val udpSender = UdpVideo.Sender()
    private val udpFrameQueue = ArrayBlockingQueue<Pair<ByteArray, Boolean>>(2)
    private val udpWriterScheduled = AtomicBoolean(false)
    // Keep only a short encoder-side backlog. If Wi-Fi cannot keep up, adapt bitrate
    // instead of allowing queued video to turn into a delayed live preview.
    private val h264Queue = ArrayBlockingQueue<Pair<Int, ByteArray>>(2)
    @Volatile private var slowH264Writes = 0
    @Volatile private var lastH264CongestionSignalAt = 0L
    private val videoWriterLock = Any()
    @Volatile private var videoWriterTarget: DataOutputStream? = null

    private class Closeable2(val c: () -> Unit)

    fun hasClient() = out != null
    fun canSendFrame() = out != null && !viaBt && !supportsH264 && !sending.get()
    fun canSendH264() = out != null && !viaBt && supportsH264
    fun lowBandwidth() = viaBt
    fun hasWifiClient() = out != null && !viaBt

    fun disableH264ForCurrentClient() {
        supportsH264 = false
        clientUdpPort = 0
        awaitingKeyFrame = true
        h264Queue.clear()
        udpFrameQueue.clear()
    }

    fun start() {
        if (running) return
        running = true
        Thread {
            try {
                val s = ServerSocket(Proto.PORT); s.reuseAddress = true; tcp = s
                while (running) {
                    val c = s.accept()
                    c.tcpNoDelay = true
                    try { c.sendBufferSize = 32 * 1024 } catch (_: Exception) {}
                    try { c.receiveBufferSize = 32 * 1024 } catch (_: Exception) {}
                    try { c.trafficClass = 0xB8 } catch (_: Exception) {}
                    val address = c.inetAddress
                    Thread { serve(c.getInputStream(), c.getOutputStream(), "Wi-Fi ${address.hostAddress}", false, address) { try { c.close() } catch (_: Exception) {} } }.start()
                }
            } catch (_: Exception) {}
        }.start()
        Thread { beacon() }.start()
    }

    private fun beacon() {
        try {
            val ds = DatagramSocket(); ds.broadcast = true
            val msg = "FILTAR|${android.os.Build.MODEL}|${Proto.PORT}".toByteArray()
            while (running) {
                try {
                    ds.send(DatagramPacket(msg, msg.size, InetAddress.getByName("255.255.255.255"), Proto.BEACON_PORT))
                    for (ni in NetworkInterface.getNetworkInterfaces()) {
                        if (!ni.isUp || ni.isLoopback) continue
                        for (ia in ni.interfaceAddresses) { val b = ia.broadcast ?: continue; ds.send(DatagramPacket(msg, msg.size, b, Proto.BEACON_PORT)) }
                    }
                } catch (_: Exception) {}
                Thread.sleep(1500)
            }
            ds.close()
        } catch (_: Exception) {}
    }

    @Suppress("MissingPermission")
    fun startBluetooth(): Boolean {
        if (btOn) return true
        val ad: BluetoothAdapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return false
        if (!ad.isEnabled) return false
        return try {
            val ss = ad.listenUsingRfcommWithServiceRecord("FilTarPro", Proto.BT_UUID)
            btServer = ss; btOn = true
            Thread {
                try { while (btOn) { val c = ss.accept(); Thread { serve(c.inputStream, c.outputStream, "Bluetooth ${c.remoteDevice?.name ?: ""}", true, null) { try { c.close() } catch (_: Exception) {} } }.start() } } catch (_: Exception) {}
                btOn = false
            }.start()
            true
        } catch (_: Exception) { false }
    }

    fun stopBluetooth() { btOn = false; try { btServer?.close() } catch (_: Exception) {}; btServer = null }

    private fun serve(i: InputStream, o: OutputStream, desc: String, bt: Boolean, remoteAddr: InetAddress?, close: () -> Unit) {
        val din = DataInputStream(java.io.BufferedInputStream(i, 32 * 1024))
        val dout = DataOutputStream(java.io.BufferedOutputStream(o, 32 * 1024))
        try {
            val h = Proto.read(din, 200)
            if (h.first != Proto.HELLO || String(h.second) != pin) { Proto.write(dout, Proto.DENY, ByteArray(0)); close(); return }
            Proto.write(dout, Proto.OK, ByteArray(0))
            try { curSock?.c?.invoke() } catch (_: Exception) {}
            h264Queue.clear(); udpFrameQueue.clear(); videoWriterTarget = null
            clientInetAddress = remoteAddr; clientUdpPort = 0
            curSock = Closeable2(close); out = dout; clientDesc = desc; viaBt = bt; supportsFrameMetadata = false; supportsH264 = false; awaitingKeyFrame = true
            onChange()
            while (true) {
                val m = Proto.read(din, 100_000)
                if (m.first == Proto.CMD) {
                    val cmd = String(m.second)
                    if (cmd == "cap frame-meta-1") {
                        if (out === dout) supportsFrameMetadata = true
                    } else if (cmd.startsWith("cap video-udp-1 ")) {
                        val port = cmd.removePrefix("cap video-udp-1 ").trim().toIntOrNull() ?: 0
                        if (out === dout && !bt && remoteAddr != null && port in 1..65535) {
                            clientInetAddress = remoteAddr
                            clientUdpPort = port
                            supportsH264 = true
                            awaitingKeyFrame = true
                            udpFrameQueue.clear()
                            h264Queue.clear()
                            latestH264Config?.let { config -> try { Proto.write(dout, Proto.FRAME_H264_CONFIG, config) } catch (_: Exception) {} }
                            startUdpWriter()
                            onRequestKeyFrame()
                        }
                    } else if (cmd == "cap video-tcp-1") {
                        if (out === dout && !bt) {
                            clientUdpPort = 0
                            supportsH264 = true
                            awaitingKeyFrame = true
                            udpFrameQueue.clear()
                            h264Queue.clear()
                            latestH264Config?.let { h264Queue.offer(Proto.FRAME_H264_CONFIG to it) }
                            startH264Writer(dout)
                            onRequestKeyFrame()
                        }
                    } else if (cmd == "cap frame-h264-1") {
                        if (out === dout && !bt) {
                            clientUdpPort = 0
                            supportsH264 = true
                            awaitingKeyFrame = true
                            udpFrameQueue.clear()
                            h264Queue.clear()
                            latestH264Config?.let { h264Queue.offer(Proto.FRAME_H264_CONFIG to it); startH264Writer(dout) }
                            onRequestKeyFrame()
                        }
                    } else if (cmd == "keyframe") {
                        if (out === dout && supportsH264 && !bt) onRequestKeyFrame()
                    } else onCmd(cmd)
                }
            }
        } catch (_: Exception) {
        } finally {
            if (out === dout) { out = null; clientDesc = null; clientInetAddress = null; clientUdpPort = 0; supportsFrameMetadata = false; supportsH264 = false; h264Queue.clear(); udpFrameQueue.clear(); onChange() }
            close()
        }
    }

    fun disconnect() { try { curSock?.c?.invoke() } catch (_: Exception) {}; out = null; clientDesc = null; clientInetAddress = null; clientUdpPort = 0; supportsFrameMetadata = false; supportsH264 = false; h264Queue.clear(); udpFrameQueue.clear(); onChange() }

    fun sendH264Config(width: Int, height: Int, csd0: ByteArray, csd1: ByteArray) {
        val packet = ByteArrayOutputStream(csd0.size + csd1.size + 16).also { bytes ->
            DataOutputStream(bytes).use { d -> d.writeInt(width); d.writeInt(height); d.writeInt(csd0.size); d.writeInt(csd1.size); d.write(csd0); d.write(csd1) }
        }.toByteArray()
        latestH264Config = packet
        val target = out ?: return
        if (viaBt || !supportsH264) return
        if (clientUdpPort > 0) {
            awaitingKeyFrame = true
            udpFrameQueue.clear()
            try { Proto.write(target, Proto.FRAME_H264_CONFIG, packet) } catch (_: Exception) {}
            onRequestKeyFrame()
            return
        }
        h264Queue.clear()
        h264Queue.offer(Proto.FRAME_H264_CONFIG to packet)
        awaitingKeyFrame = true
        startH264Writer(target)
        onRequestKeyFrame()
    }

    fun sendH264Frame(bytes: ByteArray, keyFrame: Boolean, ptsUs: Long) {
        val target = out ?: return
        if (viaBt || !supportsH264 || bytes.isEmpty()) return
        if (awaitingKeyFrame && !keyFrame) return
        val udpAddress = clientInetAddress
        val udpPort = clientUdpPort
        if (udpPort > 0 && udpAddress != null) {
            if (bytes.size > UdpVideo.MAX_FRAME_BYTES) {
                awaitingKeyFrame = true
                onNetworkCongestion()
                onRequestKeyFrame()
                return
            }
            if (!udpFrameQueue.offer(bytes to keyFrame)) {
                udpFrameQueue.clear()
                awaitingKeyFrame = true
                onNetworkCongestion()
                onRequestKeyFrame()
                if (!keyFrame || !udpFrameQueue.offer(bytes to true)) return
            }
            if (keyFrame) awaitingKeyFrame = false
            startUdpWriter()
            return
        }
        val packet = ByteArrayOutputStream(bytes.size + 9).also { buffer ->
            DataOutputStream(buffer).use { d -> d.writeLong(ptsUs); d.writeByte(if (keyFrame) 1 else 0); d.write(bytes) }
        }.toByteArray()
        if (!h264Queue.offer(Proto.FRAME_H264 to packet)) {
            h264Queue.clear()
            awaitingKeyFrame = true
            onNetworkCongestion()
            onRequestKeyFrame()
            if (!keyFrame || !h264Queue.offer(Proto.FRAME_H264 to packet)) return
        }
        if (keyFrame) awaitingKeyFrame = false
        startH264Writer(target)
    }

    private fun startUdpWriter() {
        if (!udpWriterScheduled.compareAndSet(false, true)) return
        Thread({
            try {
                while (running) {
                    val address = clientInetAddress ?: break
                    val port = clientUdpPort
                    if (port !in 1..65535) break
                    val frame = udpFrameQueue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                    if (address === clientInetAddress && port == clientUdpPort) {
                        udpSender.send(address, port, frame.first, frame.second)
                    }
                }
            } catch (_: Exception) {
            } finally {
                udpWriterScheduled.set(false)
                if (running && clientUdpPort > 0 && udpFrameQueue.isNotEmpty()) startUdpWriter()
            }
        }, "filtar-udp-tx").apply {
            priority = Thread.NORM_PRIORITY + 1
            isDaemon = true
            start()
        }
    }

    private fun startH264Writer(target: DataOutputStream) {
        synchronized(videoWriterLock) {
            if (videoWriterTarget === target) return
            videoWriterTarget = target
            Thread({
                try {
                    while (out === target) {
                        val packet = h264Queue.poll(250, TimeUnit.MILLISECONDS) ?: continue
                        val writeStartedAt = android.os.SystemClock.elapsedRealtime()
                        Proto.write(target, packet.first, packet.second)
                        if (packet.first == Proto.FRAME_H264) {
                            val writeMs = android.os.SystemClock.elapsedRealtime() - writeStartedAt
                            slowH264Writes = if (writeMs >= SLOW_H264_WRITE_MS) slowH264Writes + 1 else 0
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (slowH264Writes >= SLOW_H264_WRITES_TO_BACK_OFF &&
                                now - lastH264CongestionSignalAt >= CONGESTION_SIGNAL_INTERVAL_MS) {
                                slowH264Writes = 0
                                lastH264CongestionSignalAt = now
                                onNetworkCongestion()
                            }
                        } else {
                            slowH264Writes = 0
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    synchronized(videoWriterLock) { if (videoWriterTarget === target) videoWriterTarget = null }
                }
            }, "filtar-h264-writer").start()
        }
    }

    fun sendState(s: String) {
        val target = out ?: return
        pendingState.set(target to s)
        scheduleStateDrain()
    }

    private fun scheduleStateDrain() {
        if (!stateDrainScheduled.compareAndSet(false, true)) return
        try {
            stateExec.execute {
                try {
                    while (true) {
                        val next = pendingState.getAndSet(null) ?: break
                        val (target, state) = next
                        if (out === target) {
                            try { Proto.write(target, Proto.STATE, state.toByteArray()) } catch (_: Exception) {}
                        }
                    }
                } finally {
                    stateDrainScheduled.set(false)
                    if (pendingState.get() != null) scheduleStateDrain()
                }
            }
        } catch (_: Exception) {
            stateDrainScheduled.set(false)
        }
    }

    /** Caller must check canSendFrame() first. The bitmap must stay untouched until the send finishes (sending flag). */
    fun sendFrame(bmp: Bitmap, rotationDegrees: Int = 0, displayWidth: Int = bmp.width, displayHeight: Int = bmp.height) {
        val o = out ?: return
        if (viaBt || supportsH264) return
        val useMeta = supportsFrameMetadata
        sending.set(true)
        exec.execute {
            try {
                var b = bmp
                val bo = ByteArrayOutputStream(48_000)
                b.compress(Bitmap.CompressFormat.JPEG, 82, bo)
                val jpeg = bo.toByteArray()
                if (useMeta) {
                    val packet = ByteArrayOutputStream(jpeg.size + 24)
                    DataOutputStream(packet).use { out ->
                        out.writeInt(Proto.FRAME_META_MAGIC)
                        out.writeInt(b.width)
                        out.writeInt(b.height)
                        out.writeInt(displayWidth)
                        out.writeInt(displayHeight)
                        out.writeInt(rotationDegrees.mod(360))
                        out.write(jpeg)
                    }
                    Proto.write(o, Proto.FRAME_META, packet.toByteArray())
                } else Proto.write(o, Proto.FRAME, jpeg)
            } catch (_: Exception) {} finally { sending.set(false) }
        }
    }

    fun close() { running = false; stopBluetooth(); try { tcp?.close() } catch (_: Exception) {}; disconnect(); udpSender.close(); exec.shutdown(); stateExec.shutdown() }

    companion object {
        private const val SLOW_H264_WRITE_MS = 100L
        private const val SLOW_H264_WRITES_TO_BACK_OFF = 2
        private const val CONGESTION_SIGNAL_INTERVAL_MS = 1_500L

        fun localIps(): List<String> {
            val l = ArrayList<String>()
            try {
                for (ni in NetworkInterface.getNetworkInterfaces()) {
                    if (!ni.isUp || ni.isLoopback) continue
                    for (a in ni.inetAddresses) { val h = a.hostAddress ?: continue; if (a is java.net.Inet4Address) l.add(h) }
                }
            } catch (_: Exception) {}
            return l
        }
    }
}

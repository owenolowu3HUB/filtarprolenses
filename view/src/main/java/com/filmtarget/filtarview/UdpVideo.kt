package com.filmtarget.filtarview

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/** Small-fragment UDP transport for live H.264 access units. */
object UdpVideo {
    const val MAGIC = 0x46545631 // FTV1
    const val HEADER_SIZE = 16
    const val MAX_FRAGMENT = 1_200
    const val MAX_FRAME_BYTES = 2 * 1024 * 1024
    private const val FLAG_KEY_FRAME = 1
    private const val MAX_FRAGMENTS = (MAX_FRAME_BYTES + MAX_FRAGMENT - 1) / MAX_FRAGMENT

    class Sender : AutoCloseable {
        private val socket = DatagramSocket().apply {
            try { sendBufferSize = 256 * 1024 } catch (_: Exception) {}
            try { trafficClass = 0xB8 } catch (_: Exception) {}
        }
        private val packetBytes = ByteArray(HEADER_SIZE + MAX_FRAGMENT)
        private val header = ByteBuffer.wrap(packetBytes).order(ByteOrder.BIG_ENDIAN)
        private var nextFrameId = 0
        private val closed = AtomicBoolean(false)

        @Synchronized
        fun send(host: InetAddress, port: Int, data: ByteArray, keyFrame: Boolean) {
            if (closed.get() || port !in 1..65535 || data.isEmpty() || data.size > MAX_FRAME_BYTES) return
            val frameId = ++nextFrameId
            val fragmentCount = (data.size + MAX_FRAGMENT - 1) / MAX_FRAGMENT
            if (fragmentCount > MAX_FRAGMENTS) return
            var offset = 0
            for (index in 0 until fragmentCount) {
                val length = minOf(MAX_FRAGMENT, data.size - offset)
                header.clear()
                header.putInt(MAGIC)
                header.putInt(frameId)
                header.putShort(index.toShort())
                header.putShort(fragmentCount.toShort())
                header.put(if (keyFrame) FLAG_KEY_FRAME.toByte() else 0)
                header.put(0.toByte())
                header.putShort(length.toShort())
                System.arraycopy(data, offset, packetBytes, HEADER_SIZE, length)
                try {
                    socket.send(DatagramPacket(packetBytes, HEADER_SIZE + length, host, port))
                } catch (_: Exception) {
                    return
                }
                offset += length
            }
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) try { socket.close() } catch (_: Exception) {}
        }
    }

    class Receiver(
        private val onFrame: (data: ByteArray, size: Int, keyFrame: Boolean) -> Unit,
        private val onPacketLoss: () -> Unit
    ) : AutoCloseable {
        private val socket = DatagramSocket(null).apply {
            reuseAddress = true
            try { receiveBufferSize = 512 * 1024 } catch (_: Exception) {}
            try { trafficClass = 0xB8 } catch (_: Exception) {}
            bind(InetSocketAddress(0))
        }
        val localPort: Int get() = socket.localPort
        @Volatile private var running = true
        private val thread = Thread({ receiveLoop() }, "filtar-udp-rx").apply {
            priority = Thread.NORM_PRIORITY + 1
            isDaemon = true
            start()
        }

        private fun receiveLoop() {
            val packetBytes = ByteArray(HEADER_SIZE + MAX_FRAGMENT)
            val packet = DatagramPacket(packetBytes, packetBytes.size)
            val header = ByteBuffer.wrap(packetBytes).order(ByteOrder.BIG_ENDIAN)
            var currentFrameId: Int? = null
            var currentKeyFrame = false
            var expectedFragments = 0
            var receivedFragments = 0
            var lastFragmentSize = 0
            var delivered = false
            var received = BooleanArray(0)
            var assembly = ByteArray(MAX_FRAGMENT * 64)

            while (running) {
                try {
                    packet.length = packetBytes.size
                    socket.receive(packet)
                } catch (_: Exception) {
                    if (!running) return
                    continue
                }
                if (packet.length < HEADER_SIZE) continue
                header.position(0)
                if (header.int != MAGIC) continue
                val frameId = header.int
                val fragmentIndex = header.short.toInt() and 0xffff
                val fragmentCount = header.short.toInt() and 0xffff
                val flags = header.get().toInt() and 0xff
                header.get()
                val payloadLength = header.short.toInt() and 0xffff
                if (fragmentCount !in 1..MAX_FRAGMENTS || fragmentIndex >= fragmentCount ||
                    payloadLength !in 1..MAX_FRAGMENT || packet.length != HEADER_SIZE + payloadLength) continue
                if (fragmentIndex < fragmentCount - 1 && payloadLength != MAX_FRAGMENT) continue

                val previousId = currentFrameId
                if (previousId == null || frameId != previousId) {
                    if (previousId != null) {
                        if (frameId - previousId <= 0) continue
                        if (receivedFragments < expectedFragments || frameId != previousId + 1) {
                            try { onPacketLoss() } catch (_: Exception) {}
                        }
                    }
                    currentFrameId = frameId
                    currentKeyFrame = flags and FLAG_KEY_FRAME != 0
                    expectedFragments = fragmentCount
                    receivedFragments = 0
                    lastFragmentSize = 0
                    delivered = false
                    if (received.size < fragmentCount) received = BooleanArray(fragmentCount)
                    else java.util.Arrays.fill(received, 0, fragmentCount, false)
                    val needed = (fragmentCount - 1) * MAX_FRAGMENT + payloadLength
                    if (assembly.size < needed) assembly = ByteArray(needed)
                } else if (fragmentCount != expectedFragments || currentKeyFrame != (flags and FLAG_KEY_FRAME != 0)) {
                    continue
                }

                if (!received[fragmentIndex]) {
                    val destination = fragmentIndex * MAX_FRAGMENT
                    if (destination + payloadLength > MAX_FRAME_BYTES || destination + payloadLength > assembly.size) continue
                    System.arraycopy(packetBytes, HEADER_SIZE, assembly, destination, payloadLength)
                    received[fragmentIndex] = true
                    receivedFragments++
                    if (fragmentIndex == fragmentCount - 1) lastFragmentSize = payloadLength
                }
                if (!delivered && receivedFragments == expectedFragments && lastFragmentSize > 0) {
                    val frameSize = (expectedFragments - 1) * MAX_FRAGMENT + lastFragmentSize
                    delivered = true
                    try { onFrame(assembly, frameSize, currentKeyFrame) } catch (_: Exception) {}
                }
            }
        }

        override fun close() {
            running = false
            try { socket.close() } catch (_: Exception) {}
            try { thread.join(100) } catch (_: Exception) {}
        }
    }
}

package io.github.gallo.sonycamera.ptp

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.util.Log
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Low-level PTP protocol transport over USB bulk transfers.
 *
 * Handles sending PTP command containers and receiving response/data containers.
 * All operations are synchronous and should be called from a background thread.
 *
 * PTP container format:
 * - Bytes 0-3: Container length (little-endian uint32)
 * - Bytes 4-5: Container type (command=1, data=2, response=3, event=4)
 * - Bytes 6-7: Operation/Response code (little-endian uint16)
 * - Bytes 8-11: Transaction ID (little-endian uint32)
 * - Bytes 12+: Parameters or data payload
 */
class PtpTransport(
    private val connection: UsbDeviceConnection,
    private val bulkOut: UsbEndpoint,   // Host → Device
    private val bulkIn: UsbEndpoint,    // Device → Host
    private val interruptIn: UsbEndpoint? = null // Events (optional)
) {
    companion object {
        private const val TAG = "PtpTransport"
        // Keep USB reads packet-aligned and preserve any bytes that belong to
        // the next PTP container. Android may return more than the 12-byte PTP
        // header in one bulk transfer, and Sony can use a ZLP at a transfer
        // boundary.
        private const val BULK_IN_READ_SIZE = 64 * 1024
        private const val PTP_MAX_CONTAINER_SIZE = 128 * 1024 * 1024
        private const val PTP_RESPONSE_MAX_PARAMS_SIZE = 20
    }

    // Serializes all bulk/interrupt/control transfers on this endpoint set.
    // A single PTP operation is a sequence of transfers (command → data → response)
    // and must be atomic relative to any other caller, or we desync the pipe.
    // ReentrantLock — not Mutex — because callers are blocking and we want a
    // public method to be safe to call from within another public method.
    // Fair, so a focus command that is waiting goes next instead of being overtaken by the live-view loop.
    private val lock = ReentrantLock(true)

    private var transactionId = 0
    private var pendingBulkIn = ByteArray(0)
    private var pendingBulkInOffset = 0
    private var consecutiveZeroLengthReads = 0

    /**
     * Ensure the buffered bulk-IN stream has at least one byte ready. Reads
     * stay 512-byte aligned and any bytes beyond the current PTP field remain
     * buffered for the next field/container.
     */
    private fun fillPendingBulkIn(timeoutMs: Int): Boolean {
        if (pendingBulkInOffset < pendingBulkIn.size) return true

        pendingBulkIn = ByteArray(0)
        pendingBulkInOffset = 0
        val buffer = ByteArray(BULK_IN_READ_SIZE)
        while (true) {
            val read = connection.bulkTransfer(bulkIn, buffer, buffer.size, timeoutMs)
            if (read < 0) return false
            if (read == 0) {
                // A zero-length packet is legal USB framing. It does not
                // complete the PTP container; continue reading the stream.
                consecutiveZeroLengthReads++
                if (consecutiveZeroLengthReads > 8) {
                    Log.w(TAG, "Too many consecutive zero-length bulk-IN packets")
                    consecutiveZeroLengthReads = 0
                    return false
                }
                continue
            }

            consecutiveZeroLengthReads = 0
            pendingBulkIn = buffer.copyOf(read)
            return true
        }
    }

    /** Read exactly [byteCount] bytes from the buffered bulk-IN stream. */
    private fun readExactFromBulkIn(byteCount: Int, timeoutMs: Int): ByteArray? {
        if (byteCount < 0) return null
        if (byteCount == 0) return ByteArray(0)

        val result = ByteArray(byteCount)
        var copied = 0
        while (copied < byteCount) {
            if (!fillPendingBulkIn(timeoutMs)) return null
            val available = pendingBulkIn.size - pendingBulkInOffset
            val take = minOf(byteCount - copied, available)
            pendingBulkIn.copyInto(result, copied, pendingBulkInOffset, pendingBulkInOffset + take)
            copied += take
            pendingBulkInOffset += take
        }
        if (pendingBulkInOffset >= pendingBulkIn.size) {
            pendingBulkIn = ByteArray(0)
            pendingBulkInOffset = 0
        }
        return result
    }

    /** Discard exactly [byteCount] bytes without allocating a payload-sized array. */
    private fun discardExactFromBulkIn(byteCount: Int, timeoutMs: Int): Boolean {
        if (byteCount < 0) return false
        var remaining = byteCount
        while (remaining > 0) {
            if (!fillPendingBulkIn(timeoutMs)) return false
            val available = pendingBulkIn.size - pendingBulkInOffset
            val take = minOf(remaining, available)
            pendingBulkInOffset += take
            remaining -= take
        }
        if (pendingBulkInOffset >= pendingBulkIn.size) {
            pendingBulkIn = ByteArray(0)
            pendingBulkInOffset = 0
        }
        return true
    }

    private fun discardPendingBulkIn() {
        pendingBulkIn = ByteArray(0)
        pendingBulkInOffset = 0
        consecutiveZeroLengthReads = 0
    }

    /**
     * Full USB/PTP reset sequence. Clears stalled endpoints and resets
     * the PTP session state on the camera. Required when reconnecting
     * to a camera that had a previous PTP session.
     */
    /**
     * Gentle PTP/USB reset. This is the known-good pre-hardening sequence —
     * single cancel + single device reset + clear halt + simple drain + a
     * short settle. It's calibrated for fresh plug-ins where the camera
     * just came out of enumeration and is in a clean state.
     *
     * It intentionally does NOT try to be smart about stale sessions —
     * aggressive secondary resets were observed to wedge the Sony a6600's
     * liveview engine even after the camera was power-cycled. Stale-session
     * recovery is handled by the heavy-reset retry in
     * [UsbCameraConnectionManager.connectToDevice]: if the first OpenSession
     * fails, that path releases the USB interface, closes the device
     * handle, reopens it, and calls resetDevice again — which is the USB
     * equivalent of unplug/replug and reliably recovers stale state without
     * harming the camera.
     */
    fun resetDevice() = lock.withLock {
        discardPendingBulkIn()
        // Step 1: Cancel any pending PTP request (0x64)
        val cancelResult = connection.controlTransfer(
            0x21, 0x64, 0, 0, null, 0, 2000
        )
        Log.d(TAG, "PTP cancel request result: $cancelResult")
        Thread.sleep(100)

        // Step 2: PTP Device Reset (0x66)
        val resetResult = connection.controlTransfer(
            0x21, 0x66, 0, 0, null, 0, 5000
        )
        Log.d(TAG, "PTP device reset result: $resetResult")
        Thread.sleep(100)

        // Step 3: Clear HALT on bulk endpoints
        val clearOut = connection.controlTransfer(
            0x02, 0x01, 0, bulkOut.address, null, 0, 2000
        )
        Log.d(TAG, "Clear HALT on bulkOut (addr=${bulkOut.address}): $clearOut")

        val clearIn = connection.controlTransfer(
            0x02, 0x01, 0, bulkIn.address, null, 0, 2000
        )
        Log.d(TAG, "Clear HALT on bulkIn (addr=${bulkIn.address}): $clearIn")

        // Step 4: Drain stale data from bulk IN (leftovers from MTP service
        // probing, or a previously-interrupted transfer).
        val drainBuf = ByteArray(BULK_IN_READ_SIZE)
        var drained = 0
        var zeroPackets = 0
        while (true) {
            val read = connection.bulkTransfer(bulkIn, drainBuf, drainBuf.size, 200)
            if (read < 0) break
            if (read == 0) {
                zeroPackets++
                if (zeroPackets > 8) break
            } else {
                zeroPackets = 0
                drained += read
            }
        }
        if (drained > 0) Log.d(TAG, "Drained $drained stale bytes from bulk IN")

        // Step 5: Short settle so the camera's PTP state machine is ready
        // to accept OpenSession.
        Thread.sleep(500)
    }

    /**
     * Send a PTP command and receive the response.
     *
     * @param operationCode PTP operation code
     * @param params Up to 5 uint32 parameters
     * @return PtpResponse with response code and parameters
     */
    fun sendCommand(operationCode: Int, vararg params: Int): PtpResponse =
        sendCommand(operationCode, responseTimeoutMs = PtpConstants.USB_TIMEOUT_MS, params = params)

    /**
     * Send a PTP command with a custom response-read timeout. Useful during
     * the initial handshake where a non-responding camera should fail fast
     * (~1.5s) so we can escalate to a heavy USB reset, rather than the 5s
     * default which dominates recovery latency.
     */
    fun sendCommand(
        operationCode: Int,
        responseTimeoutMs: Int,
        vararg params: Int
    ): PtpResponse = lock.withLock {
        val txId = nextTransactionId()

        val paramBytes = params.size * 4
        val containerLength = PtpConstants.HEADER_SIZE + paramBytes
        val buffer = ByteBuffer.allocate(containerLength).order(ByteOrder.LITTLE_ENDIAN)

        buffer.putInt(containerLength)
        buffer.putShort(PtpConstants.CONTAINER_TYPE_COMMAND.toShort())
        buffer.putShort(operationCode.toShort())
        buffer.putInt(txId)
        for (param in params) {
            buffer.putInt(param)
        }

        val sent = connection.bulkTransfer(bulkOut, buffer.array(), containerLength, 10000)
        if (sent < 0) {
            Log.e(TAG, "Failed to send command 0x${operationCode.toString(16)}, bulkTransfer returned $sent")
            return@withLock PtpResponse(PtpConstants.RESP_GENERAL_ERROR, txId)
        }

        readResponse(txId, responseTimeoutMs)
    }

    /**
     * Send a PTP command that returns data (e.g., GetDeviceInfo, GetObject).
     *
     * @param operationCode PTP operation code
     * @param params Up to 5 uint32 parameters
     * @return PtpDataResponse with response code and data bytes
     */
    fun sendCommandWithData(operationCode: Int, vararg params: Int): PtpDataResponse = lock.withLock {
        val txId = nextTransactionId()

        // Build and send command container
        val paramBytes = params.size * 4
        val containerLength = PtpConstants.HEADER_SIZE + paramBytes
        val buffer = ByteBuffer.allocate(containerLength).order(ByteOrder.LITTLE_ENDIAN)

        buffer.putInt(containerLength)
        buffer.putShort(PtpConstants.CONTAINER_TYPE_COMMAND.toShort())
        buffer.putShort(operationCode.toShort())
        buffer.putInt(txId)
        for (param in params) {
            buffer.putInt(param)
        }

        val sent = connection.bulkTransfer(bulkOut, buffer.array(), containerLength, PtpConstants.USB_TIMEOUT_MS)
        if (sent != containerLength) {
            return@withLock PtpDataResponse(PtpConstants.RESP_GENERAL_ERROR, txId, ByteArray(0))
        }

        // Read data phase + response
        readDataAndResponse(txId, operationCode)
    }

    /**
     * Send a PTP command that returns data, with a custom timeout for the first read.
     * Useful for probing handles that might not have data (avoids 10s default timeout).
     */
    fun sendCommandWithDataShortTimeout(operationCode: Int, timeoutMs: Int, vararg params: Int): PtpDataResponse = lock.withLock {
        val txId = nextTransactionId()

        val paramBytes = params.size * 4
        val containerLength = PtpConstants.HEADER_SIZE + paramBytes
        val buffer = ByteBuffer.allocate(containerLength).order(ByteOrder.LITTLE_ENDIAN)

        buffer.putInt(containerLength)
        buffer.putShort(PtpConstants.CONTAINER_TYPE_COMMAND.toShort())
        buffer.putShort(operationCode.toShort())
        buffer.putInt(txId)
        for (param in params) {
            buffer.putInt(param)
        }

        val sent = connection.bulkTransfer(bulkOut, buffer.array(), containerLength, timeoutMs)
        if (sent != containerLength) {
            return@withLock PtpDataResponse(PtpConstants.RESP_GENERAL_ERROR, txId, ByteArray(0))
        }

        return@withLock readDataAndResponse(
            expectedTxId = txId,
            expectedOperationCode = operationCode,
            firstReadTimeoutMs = timeoutMs,
            transferTimeoutMs = timeoutMs
        )
    }

    /**
     * Send a PTP command with a data payload to the device (e.g., SetDevicePropValue).
     *
     * @param operationCode PTP operation code
     * @param data The data payload to send
     * @param params Up to 5 uint32 parameters
     * @return PtpResponse with response code
     */
    fun sendCommandWithDataOut(operationCode: Int, data: ByteArray, vararg params: Int): PtpResponse = lock.withLock {
        val txId = nextTransactionId()

        // Send command container
        val paramBytes = params.size * 4
        val cmdLength = PtpConstants.HEADER_SIZE + paramBytes
        val cmdBuffer = ByteBuffer.allocate(cmdLength).order(ByteOrder.LITTLE_ENDIAN)
        cmdBuffer.putInt(cmdLength)
        cmdBuffer.putShort(PtpConstants.CONTAINER_TYPE_COMMAND.toShort())
        cmdBuffer.putShort(operationCode.toShort())
        cmdBuffer.putInt(txId)
        for (param in params) {
            cmdBuffer.putInt(param)
        }

        var sent = connection.bulkTransfer(bulkOut, cmdBuffer.array(), cmdLength, PtpConstants.USB_TIMEOUT_MS)
        if (sent < 0) {
            Log.e(TAG, "DataOut cmd 0x${operationCode.toString(16)} send failed (bulkTransfer=$sent)")
            return@withLock PtpResponse(PtpConstants.RESP_GENERAL_ERROR, txId)
        }

        // Send data container
        val dataLength = PtpConstants.HEADER_SIZE + data.size
        val dataBuffer = ByteBuffer.allocate(dataLength).order(ByteOrder.LITTLE_ENDIAN)
        dataBuffer.putInt(dataLength)
        dataBuffer.putShort(PtpConstants.CONTAINER_TYPE_DATA.toShort())
        dataBuffer.putShort(operationCode.toShort())
        dataBuffer.putInt(txId)
        dataBuffer.put(data)

        sent = connection.bulkTransfer(bulkOut, dataBuffer.array(), dataLength, PtpConstants.USB_TIMEOUT_MS)
        if (sent < 0) {
            Log.e(TAG, "DataOut data phase send failed (bulkTransfer=$sent)")
            return@withLock PtpResponse(PtpConstants.RESP_GENERAL_ERROR, txId)
        }

        readResponseQuick(txId)
    }

    /**
     * Send a PTP command with a data-out phase, then receive a data-in phase and response.
     *
     * Used by Sony's proprietary image retrieval where the host sends an image type
     * payload (photo vs liveview) and the camera responds with the image data.
     *
     * Flow: Command → Data-out → Data-in → Response
     */
    fun sendCommandWithDataOutAndDataIn(
        operationCode: Int,
        dataOut: ByteArray,
        timeoutMs: Int = PtpConstants.USB_TIMEOUT_MS,
        vararg params: Int
    ): PtpDataResponse = lock.withLock {
        val txId = nextTransactionId()

        // 1. Send command container
        val paramBytes = params.size * 4
        val cmdLength = PtpConstants.HEADER_SIZE + paramBytes
        val cmdBuffer = ByteBuffer.allocate(cmdLength).order(ByteOrder.LITTLE_ENDIAN)
        cmdBuffer.putInt(cmdLength)
        cmdBuffer.putShort(PtpConstants.CONTAINER_TYPE_COMMAND.toShort())
        cmdBuffer.putShort(operationCode.toShort())
        cmdBuffer.putInt(txId)
        for (param in params) {
            cmdBuffer.putInt(param)
        }

        var sent = connection.bulkTransfer(bulkOut, cmdBuffer.array(), cmdLength, timeoutMs)
        if (sent < 0) {
            Log.e(TAG, "DataOutIn cmd 0x${operationCode.toString(16)} send failed")
            return@withLock PtpDataResponse(PtpConstants.RESP_GENERAL_ERROR, txId, ByteArray(0))
        }

        // 2. Send data-out container
        val dataOutLength = PtpConstants.HEADER_SIZE + dataOut.size
        val dataOutBuffer = ByteBuffer.allocate(dataOutLength).order(ByteOrder.LITTLE_ENDIAN)
        dataOutBuffer.putInt(dataOutLength)
        dataOutBuffer.putShort(PtpConstants.CONTAINER_TYPE_DATA.toShort())
        dataOutBuffer.putShort(operationCode.toShort())
        dataOutBuffer.putInt(txId)
        dataOutBuffer.put(dataOut)

        sent = connection.bulkTransfer(bulkOut, dataOutBuffer.array(), dataOutLength, timeoutMs)
        if (sent < 0) {
            Log.e(TAG, "DataOutIn data-out phase send failed")
            return@withLock PtpDataResponse(PtpConstants.RESP_GENERAL_ERROR, txId, ByteArray(0))
        }

        // 3. Read data-in phase + response
        readDataAndResponse(
            expectedTxId = txId,
            expectedOperationCode = operationCode,
            firstReadTimeoutMs = timeoutMs,
            transferTimeoutMs = timeoutMs
        )
    }

    /**
     * Read a PTP response with a short timeout (500ms).
     * Sony SetControlDeviceB commands may not send a response at all — the camera
     * accepts the command and executes it but stalls the IN endpoint.
     * Using a short timeout prevents blocking for 5+ seconds per command.
     */
    private fun readResponseQuick(expectedTxId: Int): PtpResponse {
        // Sony may accept a SetControlDeviceB command without returning a
        // response. Keep this timeout short while sharing the same buffered,
        // packet-safe PTP framing as every other transaction.
        return readResponse(expectedTxId, timeoutMs = 500)
    }

    /**
     * Read a PTP response container from the device.
     */
    private fun readResponse(
        expectedTxId: Int,
        timeoutMs: Int = PtpConstants.USB_TIMEOUT_MS
    ): PtpResponse {
        repeat(4) {
            val header = readExactFromBulkIn(PtpConstants.HEADER_SIZE, timeoutMs)
                ?: return PtpResponse(PtpConstants.RESP_GENERAL_ERROR, expectedTxId)
            val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val totalLength = bb.getInt()
            val type = bb.getShort().toInt() and 0xFFFF
            val code = bb.getShort().toInt() and 0xFFFF
            val txId = bb.getInt()

            if (totalLength < PtpConstants.HEADER_SIZE || totalLength > PTP_MAX_CONTAINER_SIZE) {
                Log.w(TAG, "Invalid PTP response length $totalLength")
                clearEndpoints()
                return PtpResponse(PtpConstants.RESP_GENERAL_ERROR, expectedTxId)
            }

            if (type == PtpConstants.CONTAINER_TYPE_DATA) {
                // Some Sony operations can return a data container before the
                // response. Consume it completely, preserving any following
                // response bytes already buffered from the same USB read.
                if (!discardExactFromBulkIn(totalLength - PtpConstants.HEADER_SIZE, timeoutMs)) {
                    clearEndpoints()
                    return PtpResponse(PtpConstants.RESP_GENERAL_ERROR, expectedTxId)
                }
                return@repeat
            }

            if (type != PtpConstants.CONTAINER_TYPE_RESPONSE) {
                Log.w(TAG, "Expected response container, got type $type")
                clearEndpoints()
                return PtpResponse(PtpConstants.RESP_GENERAL_ERROR, expectedTxId)
            }

            val paramBytes = totalLength - PtpConstants.HEADER_SIZE
            if (paramBytes > PTP_RESPONSE_MAX_PARAMS_SIZE) {
                if (!discardExactFromBulkIn(paramBytes, timeoutMs)) clearEndpoints()
                return PtpResponse(PtpConstants.RESP_GENERAL_ERROR, expectedTxId)
            }
            val paramsBytes = readExactFromBulkIn(paramBytes, timeoutMs)
                ?: return PtpResponse(PtpConstants.RESP_GENERAL_ERROR, expectedTxId)
            if (txId != expectedTxId) {
                Log.w(TAG, "PTP response transaction mismatch: expected=$expectedTxId actual=$txId")
                return PtpResponse(PtpConstants.RESP_GENERAL_ERROR, expectedTxId)
            }
            val paramsBuffer = ByteBuffer.wrap(paramsBytes).order(ByteOrder.LITTLE_ENDIAN)
            val params = IntArray(paramBytes / 4) { paramsBuffer.int }
            return PtpResponse(code, txId, params)
        }
        return PtpResponse(PtpConstants.RESP_GENERAL_ERROR, expectedTxId)
    }

    /**
     * Read data phase followed by response.
     */
    private fun readDataAndResponse(
        expectedTxId: Int,
        expectedOperationCode: Int,
        firstReadTimeoutMs: Int = PtpConstants.USB_TIMEOUT_MS * 2,
        transferTimeoutMs: Int = PtpConstants.USB_TIMEOUT_MS
    ): PtpDataResponse {
        val header = readExactFromBulkIn(PtpConstants.HEADER_SIZE, firstReadTimeoutMs)
            ?: run {
                Log.e(TAG, "Timed out reading PTP data header for tx=$expectedTxId")
                clearEndpoints()
                return PtpDataResponse(PtpConstants.RESP_GENERAL_ERROR, expectedTxId, ByteArray(0))
            }
        val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val totalLength = bb.getInt()
        val type = bb.getShort().toInt() and 0xFFFF
        val code = bb.getShort().toInt() and 0xFFFF
        val txId = bb.getInt()

        if (totalLength < PtpConstants.HEADER_SIZE || totalLength > PTP_MAX_CONTAINER_SIZE) {
            Log.w(TAG, "Invalid PTP data-container length $totalLength")
            clearEndpoints()
            return PtpDataResponse(PtpConstants.RESP_GENERAL_ERROR, expectedTxId, ByteArray(0))
        }

        if (type == PtpConstants.CONTAINER_TYPE_RESPONSE) {
            val parameterBytes = totalLength - PtpConstants.HEADER_SIZE
            if (parameterBytes > PTP_RESPONSE_MAX_PARAMS_SIZE) {
                if (!discardExactFromBulkIn(parameterBytes, transferTimeoutMs)) clearEndpoints()
                return PtpDataResponse(PtpConstants.RESP_GENERAL_ERROR, expectedTxId, ByteArray(0))
            }
            if (readExactFromBulkIn(parameterBytes, transferTimeoutMs) == null) {
                clearEndpoints()
                return PtpDataResponse(PtpConstants.RESP_GENERAL_ERROR, expectedTxId, ByteArray(0))
            }
            return if (txId == expectedTxId) PtpDataResponse(code, txId, ByteArray(0))
            else PtpDataResponse(PtpConstants.RESP_GENERAL_ERROR, expectedTxId, ByteArray(0))
        }

        if (type != PtpConstants.CONTAINER_TYPE_DATA) {
            Log.w(TAG, "Expected data container, got type $type")
            clearEndpoints()
            return PtpDataResponse(PtpConstants.RESP_GENERAL_ERROR, expectedTxId, ByteArray(0))
        }

        val dataSize = totalLength - PtpConstants.HEADER_SIZE
        val output = ByteArrayOutputStream(dataSize.coerceAtMost(PtpConstants.USB_TRANSFER_BUFFER_SIZE))
        var remaining = dataSize
        while (remaining > 0) {
            val chunkSize = minOf(remaining, 16 * 1024)
            val chunk = readExactFromBulkIn(chunkSize, transferTimeoutMs)
            if (chunk == null) {
                Log.e(TAG, "Incomplete PTP data payload: ${dataSize - remaining}/$dataSize bytes")
                clearEndpoints()
                return PtpDataResponse(PtpConstants.RESP_GENERAL_ERROR, expectedTxId, ByteArray(0))
            }
            output.write(chunk)
            remaining -= chunkSize
        }

        // Always consume the response before allowing another command onto
        // this session. A missing/short payload must never desynchronize the
        // next GetObject request.
        val response = readResponse(expectedTxId, transferTimeoutMs)
        if (txId != expectedTxId || code != expectedOperationCode) {
            Log.w(TAG, "PTP data container mismatch: tx=$txId code=0x${code.toString(16)}")
            return PtpDataResponse(PtpConstants.RESP_GENERAL_ERROR, expectedTxId, ByteArray(0))
        }
        return PtpDataResponse(response.responseCode, txId, output.toByteArray())
    }

    /**
     * Flush any stale data from the bulk IN pipe.
     * Call this after a sequence of commands that may have left data in the pipe.
     */
    fun flushPipe() = lock.withLock {
        discardPendingBulkIn()
        val buf = ByteArray(BULK_IN_READ_SIZE)
        var flushed = 0
        var zeroPackets = 0
        while (true) {
            val read = connection.bulkTransfer(bulkIn, buf, buf.size, 100)
            if (read < 0) break
            if (read == 0) {
                zeroPackets++
                if (zeroPackets > 8) break
            } else {
                zeroPackets = 0
                flushed += read
            }
        }
        if (flushed > 0) {
            Log.d(TAG, "Flushed $flushed stale bytes from bulk IN pipe")
        }
    }

    /**
     * Clear HALT condition on both bulk endpoints.
     * Useful for recovering from stalled pipes after error conditions.
     */
    fun clearEndpoints() = lock.withLock {
        val clearOut = connection.controlTransfer(0x02, 0x01, 0, bulkOut.address, null, 0, 2000)
        val clearIn = connection.controlTransfer(0x02, 0x01, 0, bulkIn.address, null, 0, 2000)
        Log.d(TAG, "Clear endpoints: out=$clearOut, in=$clearIn")
        // Drain anything left (reentrant — this re-enters the lock we already hold)
        flushPipe()
    }

    /**
     * Read a PTP event from the interrupt endpoint (non-blocking).
     * Returns null if no event is available.
     */
    fun readEvent(timeoutMs: Int = 100): PtpEvent? = lock.withLock {
        val endpoint = interruptIn ?: return@withLock null
        val buffer = ByteArray(PtpConstants.HEADER_SIZE + 12) // Header + up to 3 params
        val read = connection.bulkTransfer(endpoint, buffer, buffer.size, timeoutMs)

        if (read < PtpConstants.HEADER_SIZE) return@withLock null

        val bb = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN)
        val length = bb.getInt()
        val type = bb.getShort().toInt() and 0xFFFF
        val code = bb.getShort().toInt() and 0xFFFF
        val txId = bb.getInt()

        if (type != PtpConstants.CONTAINER_TYPE_EVENT) return@withLock null

        val paramCount = (read - PtpConstants.HEADER_SIZE) / 4
        val params = IntArray(paramCount) { bb.getInt() }

        PtpEvent(code, txId, params)
    }

    private fun nextTransactionId(): Int {
        transactionId++
        if (transactionId > 0xFFFFFFF) transactionId = 1
        return transactionId
    }

    fun resetTransactionId() = lock.withLock {
        // PTP requires OpenSession to use transaction ID 0. Since
        // nextTransactionId() increments before returning, start at -1 so
        // the next command is 0 and the following command is 1.
        transactionId = -1
    }
}

/** PTP response container. */
data class PtpResponse(
    val responseCode: Int,
    val transactionId: Int,
    val params: IntArray = IntArray(0)
) {
    val isSuccess: Boolean get() = PtpConstants.isSuccess(responseCode)
    override fun toString(): String = "PtpResponse(${PtpConstants.responseCodeName(responseCode)}, txId=$transactionId)"
}

/** PTP response with associated data payload. */
data class PtpDataResponse(
    val responseCode: Int,
    val transactionId: Int,
    val data: ByteArray
) {
    val isSuccess: Boolean get() = PtpConstants.isSuccess(responseCode)
    val dataSize: Int get() = data.size
}

/** PTP event from the interrupt endpoint. */
data class PtpEvent(
    val eventCode: Int,
    val transactionId: Int,
    val params: IntArray = IntArray(0)
)

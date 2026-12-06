package com.example.airplay

import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import android.view.Surface
import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dedicated hardware H.264 video decoder and mirroring socket listener (port 7100) for
 * AirPlay Screen Mirroring.
 *
 * AirPlay Mirroring keeps its OWN hardware [Surface] (in [com.example.ui.screens.MirroringScreen]),
 * completely independent from the shared Media3 ExoPlayer used for DLNA & AirPlay video/HLS.
 *
 * When merging with a local fork of `android-airplay-server` (UxPlay/JNI), your native mirroring
 * callback can feed decoded NAL units straight into [feedNalFrame] or swap [AirPlayBackend] cleanly.
 */
class AirPlayMirrorDecoder(
    val port: Int,
    private val listener: AirPlaySessionListener
) {
    companion object {
        private const val TAG = "AirPlayMirrorDecoder"
        private const val MIME_AVC = MediaFormat.MIMETYPE_VIDEO_AVC
        private const val DEFAULT_WIDTH = 1920
        private const val DEFAULT_HEIGHT = 1080
    }

    private val running = AtomicBoolean(false)
    private val mirroringActive = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var activeClientSocket: Socket? = null
    private var acceptThread: Thread? = null

    @Volatile
    private var outputSurface: Surface? = null
    private var mediaCodec: MediaCodec? = null
    private val codecLock = Any()

    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return true
        return try {
            val socket = ServerSocket(port).apply { reuseAddress = true }
            serverSocket = socket
            acceptThread = Thread({ acceptLoop(socket) }, "airplay-mirror-accept").apply {
                isDaemon = true
                start()
            }
            Log.i(TAG, "AirPlay mirroring surface listener started on port $port")
            true
        } catch (e: Exception) {
            Log.w(TAG, "Could not bind AirPlay mirroring port $port: ${e.message}")
            running.set(false)
            false
        }
    }

    fun attachSurface(surface: Surface) {
        synchronized(codecLock) {
            outputSurface = surface
            if (mirroringActive.get()) {
                configureCodecLocked(surface, DEFAULT_WIDTH, DEFAULT_HEIGHT)
            }
        }
    }

    fun detachSurface() {
        synchronized(codecLock) {
            outputSurface = null
            releaseCodecLocked()
        }
    }

    /**
     * Feeds a raw H.264 Annex-B NAL unit into the hardware [MediaCodec] bound to the mirroring [Surface].
     */
    fun feedNalFrame(nalBytes: ByteArray, ptsUs: Long) {
        synchronized(codecLock) {
            val surface = outputSurface ?: return
            if (mediaCodec == null) {
                configureCodecLocked(surface, DEFAULT_WIDTH, DEFAULT_HEIGHT)
            }
            val codec = mediaCodec ?: return
            try {
                val inputIndex = codec.dequeueInputBuffer(10_000L)
                if (inputIndex >= 0) {
                    val inputBuffer = codec.getInputBuffer(inputIndex)
                    inputBuffer?.clear()
                    inputBuffer?.put(nalBytes, 0, minOf(nalBytes.size, inputBuffer.capacity()))
                    codec.queueInputBuffer(inputIndex, 0, nalBytes.size, ptsUs, 0)
                }

                val bufferInfo = MediaCodec.BufferInfo()
                var outputIndex = codec.dequeueOutputBuffer(bufferInfo, 0L)
                while (outputIndex >= 0) {
                    // render = true draws directly onto the dedicated Mirroring SurfaceView
                    codec.releaseOutputBuffer(outputIndex, true)
                    outputIndex = codec.dequeueOutputBuffer(bufferInfo, 0L)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Mirror MediaCodec decode error: ${e.message}")
            }
        }
    }

    /** Stops the active mirroring connection without shutting down the listener. */
    fun stopActiveMirrorSession() {
        try {
            activeClientSocket?.close()
        } catch (_: Exception) {
        }
        activeClientSocket = null
        synchronized(codecLock) {
            releaseCodecLocked()
        }
        if (mirroringActive.compareAndSet(true, false)) {
            listener.onMirroringStopped()
        }
    }

    fun stop() {
        running.set(false)
        stopActiveMirrorSession()
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null
    }

    private fun acceptLoop(server: ServerSocket) {
        while (running.get() && !server.isClosed) {
            try {
                val client = server.accept()
                handleMirrorClient(client)
            } catch (e: Exception) {
                if (running.get()) {
                    Log.w(TAG, "Mirror accept loop interrupted: ${e.message}")
                }
            }
        }
    }

    private fun handleMirrorClient(client: Socket) {
        // Close any previous mirroring client cleanly ("newest session wins")
        stopActiveMirrorSession()
        activeClientSocket = client
        mirroringActive.set(true)
        listener.onMirroringStarted(DEFAULT_WIDTH, DEFAULT_HEIGHT)

        try {
            val input = DataInputStream(client.getInputStream())
            while (running.get() && !client.isClosed) {
                // Read length-prefixed payload header (4-byte big-endian frame size, capped at 8 MB)
                val frameLength = input.readInt()
                if (frameLength <= 0 || frameLength > 8 * 1024 * 1024) break
                val payload = ByteArray(frameLength)
                input.readFully(payload)
                feedNalFrame(payload, System.nanoTime() / 1000L)
            }
        } catch (_: Exception) {
            // Stream closed by sender or interrupted by session arbitration
        } finally {
            try {
                client.close()
            } catch (_: Exception) {
            }
            if (activeClientSocket === client) {
                activeClientSocket = null
            }
            synchronized(codecLock) {
                releaseCodecLocked()
            }
            if (mirroringActive.compareAndSet(true, false)) {
                listener.onMirroringStopped()
            }
        }
    }

    private fun configureCodecLocked(surface: Surface, width: Int, height: Int) {
        releaseCodecLocked()
        try {
            val format = MediaFormat.createVideoFormat(MIME_AVC, width, height)
            val codec = MediaCodec.createDecoderByType(MIME_AVC)
            codec.configure(format, surface, null, 0)
            codec.start()
            mediaCodec = codec
        } catch (e: Exception) {
            Log.e(TAG, "Failed to configure H.264 mirroring MediaCodec: ${e.message}")
            mediaCodec = null
        }
    }

    private fun releaseCodecLocked() {
        mediaCodec?.let { codec ->
            try {
                codec.stop()
            } catch (_: Exception) {
            }
            try {
                codec.release()
            } catch (_: Exception) {
            }
        }
        mediaCodec = null
    }
}

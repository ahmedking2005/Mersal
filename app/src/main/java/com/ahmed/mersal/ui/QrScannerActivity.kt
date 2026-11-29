package com.ahmed.mersal.ui

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import com.ahmed.mersal.AppCore
import com.ahmed.mersal.R
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlin.math.max

/**
 * QR scanner screen (pushed from the Send page — NOT a bottom tab).
 * Camera2 preview + ImageReader YUV frames decoded with ZXing core on the
 * camera thread; a gallery fallback decodes a picked image the same way.
 * The CAMERA permission is requested only when this screen opens.
 * Result contract: RESULT_OK with EXTRA_TEXT = the raw decoded text;
 * MainActivity decides what the text means (Mersal payload vs foreign QR).
 */
class QrScannerActivity : Activity() {

    private lateinit var textureView: TextureView
    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    @Volatile private var delivered = false
    @Volatile private var decoding = false

    override fun onCreate(savedInstanceState: Bundle?) {
        if (!Glass.isNight(this)) setTheme(R.style.AppThemeLight)
        super.onCreate(savedInstanceState)
        AppCore.init(this)

        val root = Glass.rootLayout(this)
        root.addView(Glass.largeTitle(this, getString(R.string.scanner_title), getString(R.string.scanner_hint)))

        val card = Glass.card(this)
        val previewBox = FrameLayout(this)
        previewBox.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, Glass.dp(this, 340)
        )
        textureView = TextureView(this)
        textureView.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        )
        previewBox.addView(textureView)
        card.addView(previewBox)
        root.addView(card)

        val actions = Glass.card(this)
        val row = Glass.row(this)
        row.addView(Glass.capsuleButton(this, getString(R.string.scanner_gallery)) { pickImage() })
        row.addView(Glass.capsuleButton(this, getString(R.string.qr_close)) { finish() })
        actions.addView(row)
        root.addView(actions)
        setContentView(root)

        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                maybeStartCamera()
            }
            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                closeCamera()
                return true
            }
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }

        if (checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.CAMERA), REQ_CAMERA)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_CAMERA) return
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            maybeStartCamera()
        } else {
            toast(getString(R.string.qr_perm_denied))
            finish()
        }
    }

    override fun onDestroy() {
        closeCamera()
        super.onDestroy()
    }

    // ---------------- camera ----------------

    private fun maybeStartCamera() {
        if (delivered || cameraDevice != null) return
        if (checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        if (!textureView.isAvailable) return
        try {
            cameraThread = HandlerThread("mersal-qr-cam").apply { start() }
            cameraHandler = Handler(cameraThread!!.looper)
            val manager = getSystemService(CameraManager::class.java) ?: return
            val cameraId = manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull() ?: run {
                toast(getString(R.string.qr_no_camera)); finish(); return
            }
            val map = manager.getCameraCharacteristics(cameraId)
                .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888)?.toList() ?: emptyList()
            val size = sizes.filter { it.width <= 1280 && it.height <= 1280 }
                .maxByOrNull { it.width.toLong() * it.height } ?: sizes.firstOrNull() ?: Size(640, 480)

            reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 3)
            reader!!.setOnImageAvailableListener({ r -> onFrame(r) }, cameraHandler)

            textureView.surfaceTexture?.setDefaultBufferSize(size.width, size.height)
            @Suppress("MissingPermission")
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    cameraDevice = device
                    createSession()
                }
                override fun onDisconnected(device: CameraDevice) {
                    device.close(); if (cameraDevice === device) cameraDevice = null
                }
                override fun onError(device: CameraDevice, error: Int) {
                    device.close(); if (cameraDevice === device) cameraDevice = null
                }
            }, cameraHandler)
        } catch (e: Exception) {
            toast(getString(R.string.qr_no_camera))
        }
    }

    private fun createSession() {
        val device = cameraDevice ?: return
        val texture = textureView.surfaceTexture ?: return
        val previewSurface = Surface(texture)
        val readerSurface = reader?.surface ?: return
        try {
            @Suppress("DEPRECATION")
            device.createCaptureSession(
                listOf(previewSurface, readerSurface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        session = s
                        try {
                            val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                            req.addTarget(previewSurface)
                            req.addTarget(readerSurface)
                            req.set(
                                CaptureRequest.CONTROL_AF_MODE,
                                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                            )
                            s.setRepeatingRequest(req.build(), null, cameraHandler)
                        } catch (e: Exception) {}
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) {}
                },
                cameraHandler
            )
        } catch (e: Exception) {}
    }

    private fun onFrame(r: ImageReader) {
        val image = try { r.acquireLatestImage() } catch (e: Exception) { null } ?: return
        try {
            if (delivered || decoding) return
            decoding = true
            val text = decodeYuv(image)
            if (text != null) {
                delivered = true
                runOnUiThread { deliver(text) }
            }
        } catch (e: Exception) {
            // garbage frame — keep scanning
        } finally {
            decoding = false
            try { image.close() } catch (e: Exception) {}
        }
    }

    private fun decodeYuv(image: android.media.Image): String? {
        val plane = image.planes[0]
        val w = image.width
        val h = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val buffer = plane.buffer
        val data: ByteArray
        val dataWidth: Int
        if (pixelStride == 1) {
            data = ByteArray(buffer.remaining())
            buffer.get(data)
            dataWidth = rowStride
        } else {
            // Rare: Y samples are strided — repack tightly, pixel by pixel.
            data = ByteArray(w * h)
            val rowBuf = ByteArray(rowStride)
            for (row in 0 until h) {
                buffer.position(row * rowStride)
                val toRead = minOf(rowStride, buffer.remaining())
                buffer.get(rowBuf, 0, toRead)
                for (col in 0 until w) data[row * w + col] = rowBuf[col * pixelStride]
            }
            dataWidth = w
        }
        val source = PlanarYUVLuminanceSource(data, dataWidth, h, 0, 0, w, h, false)
        return decodeWith(source) ?: decodeWith(source.invert())
    }

    private fun decodeWith(source: com.google.zxing.LuminanceSource): String? {
        return try {
            QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
        } catch (e: Exception) {
            null
        }
    }

    private fun closeCamera() {
        try { session?.close() } catch (e: Exception) {}
        session = null
        try { cameraDevice?.close() } catch (e: Exception) {}
        cameraDevice = null
        try { reader?.close() } catch (e: Exception) {}
        reader = null
        try { cameraThread?.quitSafely() } catch (e: Exception) {}
        cameraThread = null
        cameraHandler = null
    }

    // ---------------- gallery fallback ----------------

    private fun pickImage() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        intent.type = "image/*"
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        startActivityForResult(intent, REQ_GALLERY)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_GALLERY || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        Thread({
            val text = decodeGallery(uri)
            runOnUiThread {
                if (text != null) {
                    delivered = true
                    deliver(text)
                } else {
                    toast(getString(R.string.qr_not_found))
                }
            }
        }, "mersal-qr-gallery").apply { isDaemon = true; start() }
    }

    private fun decodeGallery(uri: Uri): String? {
        return try {
            val original = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                ?: return null
            val scale = max(1, max(original.width, original.height) / 1600)
            val bmp: Bitmap = if (scale > 1) {
                Bitmap.createScaledBitmap(original, original.width / scale, original.height / scale, true)
            } else original
            val pixels = IntArray(bmp.width * bmp.height)
            bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            val source = RGBLuminanceSource(bmp.width, bmp.height, pixels)
            val reader = QRCodeReader()
            try {
                reader.decode(BinaryBitmap(HybridBinarizer(source))).text
            } catch (e: Exception) {
                try {
                    reader.decode(BinaryBitmap(HybridBinarizer(source.invert()))).text
                } catch (e2: Exception) {
                    null
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    // ---------------- result ----------------

    private fun deliver(text: String) {
        setResult(RESULT_OK, Intent().putExtra(EXTRA_TEXT, text))
        finish()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val EXTRA_TEXT = "qr_text"
        private const val REQ_CAMERA = 501
        private const val REQ_GALLERY = 502
    }
}

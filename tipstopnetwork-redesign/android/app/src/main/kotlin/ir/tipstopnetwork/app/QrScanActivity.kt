package ir.tipstopnetwork.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.TextView
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * QR scanner for Xray profile import: Camera2 preview + ZXing core
 * decoding (Apache-2.0, see NOTICE.md). No ML Kit / Play services,
 * so it works on every device including TV boxes with a camera.
 * Returns the decoded text in [EXTRA_RESULT]; the Dart side
 * validates it as config links before saving anything.
 */
class QrScanActivity : Activity() {

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private val finished = AtomicBoolean(false)
    private val decoding = AtomicBoolean(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        val preview = TextureView(this)
        root.addView(
            preview,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        val hint = TextView(this).apply {
            text = "QR کانفیگ را جلوی دوربین بگیر · Point the camera at the config QR"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 15f
            gravity = Gravity.CENTER
            setBackgroundColor(0x66000000)
            setPadding(24, 16, 24, 16)
        }
        root.addView(
            hint,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            ),
        )
        setContentView(root)

        if (checkSelfPermission(Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 7272)
            return
        }
        startCamera(preview)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7272 &&
            grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        ) {
            val preview = (window.decorView as? FrameLayout)
                ?.getChildAt(0) as? TextureView
            if (preview != null) startCamera(preview) else finish()
        } else {
            setResult(RESULT_CANCELED)
            finish()
        }
    }

    private fun startCamera(preview: TextureView) {
        thread = HandlerThread("tipfree-qr").apply { start() }
        handler = Handler(thread!!.looper)
        if (preview.isAvailable) openCamera(preview)
        else preview.surfaceTextureListener =
            object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(
                    surface: SurfaceTexture, width: Int, height: Int,
                ) = openCamera(preview)

                override fun onSurfaceTextureSizeChanged(
                    surface: SurfaceTexture, width: Int, height: Int,
                ) {}

                override fun onSurfaceTextureDestroyed(
                    surface: SurfaceTexture,
                ): Boolean = true

                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
            }
    }

    private fun openCamera(preview: TextureView) {
        val manager = getSystemService(CameraManager::class.java) ?: run {
            finish(); return
        }
        val cameraId = manager.cameraIdList.firstOrNull { id ->
            manager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_BACK
        } ?: manager.cameraIdList.firstOrNull() ?: run { finish(); return }
        try {
            @Suppress("MissingPermission")
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    camera = device
                    startSession(preview, device)
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close(); finish()
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close(); finish()
                }
            }, handler)
        } catch (_: Exception) {
            finish()
        }
    }

    private fun startSession(preview: TextureView, device: CameraDevice) {
        val texture = preview.surfaceTexture ?: return
        texture.setDefaultBufferSize(1280, 720)
        val previewSurface = Surface(texture)
        val imageReader = ImageReader.newInstance(
            1280, 720, ImageFormat.YUV_420_888, 2,
        )
        reader = imageReader
        imageReader.setOnImageAvailableListener({ r ->
            val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                if (!finished.get() && decoding.compareAndSet(false, true)) {
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val rowStride = plane.rowStride
                    val width = image.width
                    val height = image.height
                    val data = ByteArray(width * height)
                    if (rowStride == width) {
                        buffer.get(data, 0, minOf(data.size, buffer.remaining()))
                    } else {
                        val row = ByteArray(rowStride)
                        for (y in 0 until height) {
                            buffer.get(row, 0, minOf(rowStride, buffer.remaining()))
                            System.arraycopy(row, 0, data, y * width, width)
                        }
                    }
                    decode(data, width, height)
                    decoding.set(false)
                }
            } catch (_: Exception) {
                decoding.set(false)
            } finally {
                image.close()
            }
        }, handler)
        try {
            @Suppress("DEPRECATION")
            device.createCaptureSession(
                listOf(previewSurface, imageReader.surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        session = s
                        val request = device.createCaptureRequest(
                            CameraDevice.TEMPLATE_PREVIEW,
                        ).apply {
                            addTarget(previewSurface)
                            addTarget(imageReader.surface)
                            set(
                                CaptureRequest.CONTROL_AF_MODE,
                                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
                            )
                        }
                        runCatching {
                            s.setRepeatingRequest(request.build(), null, handler)
                        }
                    }

                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        finish()
                    }
                },
                handler,
            )
        } catch (_: Exception) {
            finish()
        }
    }

    private fun decode(data: ByteArray, width: Int, height: Int) {
        val source = object : LuminanceSource(width, height) {
            override fun getRow(y: Int, row: ByteArray?): ByteArray {
                val out = if (row != null && row.size >= width) row
                else ByteArray(width)
                System.arraycopy(data, y * width, out, 0, width)
                return out
            }

            override fun getMatrix(): ByteArray = data
        }
        val reader = MultiFormatReader().apply {
            setHints(
                mapOf(
                    DecodeHintType.POSSIBLE_FORMATS to
                        listOf(com.google.zxing.BarcodeFormat.QR_CODE),
                    DecodeHintType.TRY_HARDER to true,
                ),
            )
        }
        val result = runCatching {
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(source)))
        }.getOrNull() ?: return
        if (finished.compareAndSet(false, true)) {
            runOnUiThread {
                setResult(
                    RESULT_OK,
                    Intent().putExtra(EXTRA_RESULT, result.text),
                )
                finish()
            }
        }
    }

    override fun onDestroy() {
        runCatching { session?.close() }
        runCatching { camera?.close() }
        runCatching { reader?.close() }
        thread?.quitSafely()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_RESULT = "qr_result"
    }
}

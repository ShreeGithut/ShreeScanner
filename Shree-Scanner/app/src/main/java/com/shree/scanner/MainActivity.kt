package com.shree.scanner

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.graphics.Color
import android.view.HapticFeedbackConstants
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var panel: View
    private lateinit var typeText: TextView
    private lateinit var resultText: TextView
    private lateinit var openBtn: Button
    private lateinit var hintText: TextView
    private lateinit var torchBtn: ImageButton

    private var camera: Camera? = null
    private var torchOn = false
    @Volatile private var scanning = true
    private var lastValue = ""

    private val executor = Executors.newSingleThreadExecutor()
    private val scanner = BarcodeScanning.getClient()

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera()
            else Toast.makeText(this, "Camera permission is required", Toast.LENGTH_LONG).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        panel = findViewById(R.id.panel)
        typeText = findViewById(R.id.typeText)
        resultText = findViewById(R.id.resultText)
        openBtn = findViewById(R.id.openBtn)
        hintText = findViewById(R.id.hintText)
        torchBtn = findViewById(R.id.torchBtn)

        torchBtn.setOnClickListener {
            torchOn = !torchOn
            camera?.cameraControl?.enableTorch(torchOn)
            torchBtn.setColorFilter(if (torchOn) Color.parseColor("#FFD60A") else Color.WHITE)
        }
        findViewById<Button>(R.id.copyBtn).setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("scan", lastValue))
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
        }
        openBtn.setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(lastValue)))
            } catch (e: Exception) {
                Toast.makeText(this, "Can't open this", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<Button>(R.id.shareBtn).setOnClickListener {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, lastValue)
            }
            startActivity(Intent.createChooser(send, "Share"))
        }
        findViewById<Button>(R.id.againBtn).setOnClickListener { hidePanel() }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) startCamera() else permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    @androidx.annotation.OptIn(ExperimentalGetImage::class)
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build()
                .also { it.setSurfaceProvider(previewView.surfaceProvider) }

            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()

            analysis.setAnalyzer(executor) { proxy ->
                val media = proxy.image
                if (media == null || !scanning) {
                    proxy.close()
                    return@setAnalyzer
                }
                val image = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
                scanner.process(image)
                    .addOnSuccessListener { codes ->
                        val hit = codes.firstOrNull { !it.rawValue.isNullOrEmpty() }
                        if (hit != null && scanning) onScanned(hit)
                    }
                    .addOnCompleteListener { proxy.close() }
            }

            provider.unbindAll()
            camera = provider.bindToLifecycle(
                this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis
            )
        }, ContextCompat.getMainExecutor(this))
    }

    private fun onScanned(code: Barcode) {
        scanning = false
        val value = code.rawValue ?: return
        lastValue = value
        runOnUiThread {
            typeText.text = formatName(code.format)
            resultText.text = value
            openBtn.visibility =
                if (value.startsWith("http://") || value.startsWith("https://")) View.VISIBLE
                else View.GONE
            hintText.visibility = View.GONE
            previewView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            panel.visibility = View.INVISIBLE
            panel.doOnLayout {
                panel.translationY = panel.height.toFloat()
                panel.visibility = View.VISIBLE
                panel.animate().translationY(0f).setDuration(260)
                    .setInterpolator(DecelerateInterpolator()).start()
            }
        }
    }

    private fun hidePanel() {
        panel.animate().translationY(panel.height.toFloat()).setDuration(200)
            .withEndAction {
                panel.visibility = View.INVISIBLE
                hintText.visibility = View.VISIBLE
                scanning = true
            }.start()
    }

    private fun formatName(f: Int) = when (f) {
        Barcode.FORMAT_QR_CODE -> "QR code"
        Barcode.FORMAT_EAN_13 -> "EAN-13"
        Barcode.FORMAT_EAN_8 -> "EAN-8"
        Barcode.FORMAT_UPC_A -> "UPC-A"
        Barcode.FORMAT_UPC_E -> "UPC-E"
        Barcode.FORMAT_CODE_128 -> "Code 128"
        Barcode.FORMAT_CODE_39 -> "Code 39"
        Barcode.FORMAT_DATA_MATRIX -> "Data Matrix"
        Barcode.FORMAT_PDF417 -> "PDF417"
        Barcode.FORMAT_AZTEC -> "Aztec"
        else -> "Barcode"
    }

    override fun onDestroy() {
        super.onDestroy()
        scanner.close()
        executor.shutdown()
    }
}

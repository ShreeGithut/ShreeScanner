package com.shree.scanner

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.util.Size
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private class Item(val raw: String, val sym: String)

    private val items = ArrayList<Item>()
    private var camera: Camera? = null
    private var torchOn = false
    private var lastRaw = ""
    private var lastAt = 0L
    private val exec = Executors.newSingleThreadExecutor()
    private val scanner = BarcodeScanning.getClient()
    private val tone by lazy { ToneGenerator(AudioManager.STREAM_MUSIC, 80) }
    private lateinit var prefs: SharedPreferences
    private lateinit var listBox: LinearLayout
    private lateinit var countView: TextView
    private val gray = 0xFF8E949B.toInt()

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startCamera() else Toast.makeText(this, "Camera permission is needed to scan", Toast.LENGTH_LONG).show()
    }
    private val pickPhoto = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scanPhoto(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = getSharedPreferences("scan", Context.MODE_PRIVATE)
        listBox = findViewById(R.id.list)
        countView = findViewById(R.id.count)
        load()
        refresh()

        findViewById<TextView>(R.id.clear).setOnClickListener {
            items.clear(); save(); refresh()
        }
        findViewById<TextView>(R.id.gallery).setOnClickListener { pickPhoto.launch("image/*") }
        val torch = findViewById<TextView>(R.id.torch)
        torch.setOnClickListener {
            torchOn = !torchOn
            camera?.cameraControl?.enableTorch(torchOn)
            torch.alpha = if (torchOn) 1f else 0.6f
        }

        val preview = findViewById<PreviewView>(R.id.preview)
        val zoom = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val z = camera?.cameraInfo?.zoomState?.value ?: return true
                camera?.cameraControl?.setZoomRatio(z.zoomRatio * d.scaleFactor)
                return true
            }
        })
        preview.setOnTouchListener { v, e ->
            zoom.onTouchEvent(e)
            if (e.action == MotionEvent.ACTION_UP) v.performClick()
            true
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            askCamera.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(findViewById<PreviewView>(R.id.preview).surfaceProvider)
            val analysis = ImageAnalysis.Builder()
                .setTargetResolution(Size(1280, 720))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(exec) { analyze(it) }
            provider.unbindAll()
            camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
        }, ContextCompat.getMainExecutor(this))
    }

    @androidx.annotation.OptIn(ExperimentalGetImage::class)
    private fun analyze(proxy: ImageProxy) {
        val media = proxy.image
        if (media == null) { proxy.close(); return }
        scanner.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
            .addOnSuccessListener { list -> list.firstOrNull()?.let { addScan(it) } }
            .addOnCompleteListener { proxy.close() }
    }

    private fun scanPhoto(uri: android.net.Uri) {
        try {
            lastRaw = ""
            scanner.process(InputImage.fromFilePath(this, uri))
                .addOnSuccessListener { list ->
                    if (list.isEmpty()) Toast.makeText(this, "No code found in that photo", Toast.LENGTH_SHORT).show()
                    else list.forEach { addScan(it) }
                }
        } catch (e: Exception) {
            Toast.makeText(this, "Could not open that photo", Toast.LENGTH_SHORT).show()
        }
    }

    private fun symbology(format: Int, raw: String): String {
        val name = when (format) {
            Barcode.FORMAT_QR_CODE -> "QR_CODE"
            Barcode.FORMAT_CODE_128 -> "CODE128"
            Barcode.FORMAT_CODE_39 -> "CODE39"
            Barcode.FORMAT_CODE_93 -> "CODE93"
            Barcode.FORMAT_CODABAR -> "CODABAR"
            Barcode.FORMAT_EAN_13 -> "EAN_13"
            Barcode.FORMAT_EAN_8 -> "EAN_8"
            Barcode.FORMAT_ITF -> "ITF"
            Barcode.FORMAT_UPC_A -> "UPC_A"
            Barcode.FORMAT_UPC_E -> "UPC_E"
            Barcode.FORMAT_PDF417 -> "PDF417"
            Barcode.FORMAT_AZTEC -> "AZTEC"
            Barcode.FORMAT_DATA_MATRIX -> "DATA_MATRIX"
            else -> "BARCODE"
        }
        val canBeGs1 = format == Barcode.FORMAT_CODE_128 || format == Barcode.FORMAT_DATA_MATRIX ||
            format == Barcode.FORMAT_QR_CODE || format == Barcode.FORMAT_AZTEC || format == Barcode.FORMAT_PDF417
        return if (canBeGs1 && Gs1.rows(raw) != null) "GS1_$name" else name
    }

    private fun addScan(b: Barcode) {
        val raw = b.rawValue ?: return
        val now = System.currentTimeMillis()
        if (raw == lastRaw && now - lastAt < 2500) { lastAt = now; return }
        lastRaw = raw; lastAt = now
        items.add(0, Item(raw, symbology(b.format, raw)))
        while (items.size > 200) items.removeAt(items.size - 1)
        save(); refresh()
        tone.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun tv(t: String, sp: Float, color: Int, bold: Boolean) = TextView(this).apply {
        text = t; textSize = sp; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun card(item: Item): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
        }
        box.addView(tv(item.raw, 19f, Color.BLACK, false))
        box.addView(tv(item.sym, 14f, gray, false))
        if (item.sym.startsWith("GS1")) {
            Gs1.rows(item.raw)?.forEach { (label, value) ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, dp(10), 0, 0)
                }
                val l = tv(label, 15f, Color.BLACK, true)
                val v = tv(value, 15f, gray, false)
                row.addView(l, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                box.addView(row)
            }
        }
        wrap.addView(box)
        wrap.addView(View(this).apply { setBackgroundColor(0xFFEEEEEE.toInt()) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)))
        wrap.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("scan", item.raw))
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
        }
        return wrap
    }

    private fun refresh() {
        countView.text = "${items.size} item${if (items.size == 1) "" else "s"} scanned"
        listBox.removeAllViews()
        if (items.isEmpty()) {
            listBox.addView(tv("Point the camera at a QR code or barcode, or tap Gallery to scan a photo.", 15f, gray, false)
                .apply { setPadding(dp(22), dp(30), dp(22), 0) })
        } else {
            items.forEach { listBox.addView(card(it)) }
        }
    }

    private fun save() {
        val arr = JSONArray()
        items.forEach { arr.put(JSONObject().put("r", it.raw).put("s", it.sym)) }
        prefs.edit().putString("items", arr.toString()).apply()
    }

    private fun load() {
        try {
            val arr = JSONArray(prefs.getString("items", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                items.add(Item(o.getString("r"), o.getString("s")))
            }
        } catch (e: Exception) { items.clear() }
    }

    override fun onDestroy() {
        scanner.close()
        exec.shutdown()
        tone.release()
        super.onDestroy()
    }
}

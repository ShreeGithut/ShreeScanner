package com.shree.scanner

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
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
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors

data class Scan(val value: String, val tag: String, val time: Long)
data class Kind(val label: String, val action: String?, val uri: String?)

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var cornerView: ImageView
    private lateinit var scanLine: View
    private lateinit var hintText: TextView
    private lateinit var zoomText: TextView
    private lateinit var dock: View
    private lateinit var torchBtn: View
    private lateinit var torchIcon: ImageView
    private lateinit var panel: View
    private lateinit var typeText: TextView
    private lateinit var resultText: TextView
    private lateinit var openBtn: Button
    private lateinit var historyView: View
    private lateinit var historyList: ListView
    private lateinit var emptyText: TextView

    private var camera: Camera? = null
    private var torchOn = false
    @Volatile private var scanning = true
    private var sheetShown = false
    private var lastValue = ""
    private var actionUri: String? = null

    private val handler = Handler(Looper.getMainLooper())
    private var tone: ToneGenerator? = null
    private val executor = Executors.newSingleThreadExecutor()
    private val scanner = BarcodeScanning.getClient()
    private val prefs by lazy { getSharedPreferences("scans", Context.MODE_PRIVATE) }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera()
            else toast("Camera permission is required")
        }

    private val pickImage =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) scanFromImage(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        cornerView = findViewById(R.id.cornerView)
        scanLine = findViewById(R.id.scanLine)
        hintText = findViewById(R.id.hintText)
        zoomText = findViewById(R.id.zoomText)
        dock = findViewById(R.id.dock)
        torchBtn = findViewById(R.id.torchBtn)
        torchIcon = findViewById(R.id.torchIcon)
        panel = findViewById(R.id.panel)
        typeText = findViewById(R.id.typeText)
        resultText = findViewById(R.id.resultText)
        openBtn = findViewById(R.id.openBtn)
        historyView = findViewById(R.id.historyView)
        historyList = findViewById(R.id.historyList)
        emptyText = findViewById(R.id.emptyText)

        tone = try { ToneGenerator(AudioManager.STREAM_MUSIC, 70) } catch (e: Exception) { null }

        // animated scan line
        val d = resources.displayMetrics.density
        ObjectAnimator.ofFloat(scanLine, "translationY", -110 * d, 110 * d).apply {
            duration = 1800
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }

        // pinch to zoom
        val zoomDetector = ScaleGestureDetector(this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val cam = camera ?: return true
                    val z = cam.cameraInfo.zoomState.value ?: return true
                    val r = (z.zoomRatio * detector.scaleFactor)
                        .coerceIn(z.minZoomRatio, z.maxZoomRatio)
                    cam.cameraControl.setZoomRatio(r)
                    showZoom(r)
                    return true
                }
            })
        previewView.setOnTouchListener { v, e ->
            zoomDetector.onTouchEvent(e)
            if (e.action == MotionEvent.ACTION_UP) v.performClick()
            true
        }

        torchBtn.setOnClickListener {
            torchOn = !torchOn
            camera?.cameraControl?.enableTorch(torchOn)
            torchIcon.setColorFilter(if (torchOn) Color.parseColor("#FFD60A") else Color.WHITE)
        }
        findViewById<View>(R.id.galleryBtn).setOnClickListener { pickImage.launch("image/*") }
        findViewById<View>(R.id.historyBtn).setOnClickListener { openHistory() }
        findViewById<Button>(R.id.closeBtn).setOnClickListener { closeHistory() }
        findViewById<Button>(R.id.clearBtn).setOnClickListener {
            prefs.edit().remove("h").apply()
            refreshHistory()
        }
        historyList.setOnItemClickListener { _, _, pos, _ ->
            val item = loadHistory().getOrNull(pos) ?: return@setOnItemClickListener
            historyView.visibility = View.GONE
            showResult(item.value, item.tag)
        }

        findViewById<Button>(R.id.copyBtn).setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("scan", lastValue))
            toast("Copied")
        }
        openBtn.setOnClickListener {
            val u = actionUri ?: return@setOnClickListener
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
            } catch (e: Exception) {
                toast("Can't open this")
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

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    historyView.visibility == View.VISIBLE -> closeHistory()
                    sheetShown -> hidePanel()
                    else -> finish()
                }
            }
        })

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

    private fun scanFromImage(uri: Uri) {
        try {
            val img = InputImage.fromFilePath(this, uri)
            scanner.process(img)
                .addOnSuccessListener { codes ->
                    val hit = codes.firstOrNull { !it.rawValue.isNullOrEmpty() }
                    if (hit != null) onScanned(hit) else toast("No code found in this image")
                }
                .addOnFailureListener { toast("Couldn't read this image") }
        } catch (e: Exception) {
            toast("Couldn't open this image")
        }
    }

    private fun onScanned(code: Barcode) {
        val value = code.rawValue ?: return
        scanning = false
        val tag = classify(value).label + " · " + formatName(code.format)
        addHistory(Scan(value, tag, System.currentTimeMillis()))
        tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
        runOnUiThread {
            previewView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            showResult(value, tag)
        }
    }

    private fun showResult(value: String, tag: String) {
        scanning = false
        lastValue = value
        val kind = classify(value)
        actionUri = kind.uri
        typeText.text = tag
        resultText.text = display(value)
        if (kind.action != null) {
            openBtn.text = kind.action
            openBtn.visibility = View.VISIBLE
        } else {
            openBtn.visibility = View.GONE
        }
        hintText.visibility = View.GONE
        scanLine.visibility = View.INVISIBLE
        dock.visibility = View.INVISIBLE
        cornerView.setColorFilter(Color.parseColor("#30D158"))
        sheetShown = true
        panel.visibility = View.INVISIBLE
        panel.doOnLayout {
            panel.translationY = panel.height.toFloat()
            panel.visibility = View.VISIBLE
            panel.animate().translationY(0f).setDuration(260)
                .setInterpolator(DecelerateInterpolator()).start()
        }
    }

    private fun hidePanel() {
        panel.animate().translationY(panel.height.toFloat()).setDuration(200)
            .withEndAction {
                panel.visibility = View.INVISIBLE
                hintText.visibility = View.VISIBLE
                scanLine.visibility = View.VISIBLE
                dock.visibility = View.VISIBLE
                cornerView.setColorFilter(Color.WHITE)
                sheetShown = false
                scanning = true
            }.start()
    }

    private fun showZoom(r: Float) {
        zoomText.text = String.format(Locale.US, "%.1f×", r)
        zoomText.visibility = View.VISIBLE
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ zoomText.visibility = View.GONE }, 1200)
    }

    // ---- history ----
    private fun openHistory() {
        scanning = false
        refreshHistory()
        historyView.alpha = 0f
        historyView.visibility = View.VISIBLE
        historyView.animate().alpha(1f).setDuration(180).start()
    }

    private fun closeHistory() {
        historyView.visibility = View.GONE
        if (!sheetShown) scanning = true
    }

    private fun refreshHistory() {
        val items = loadHistory()
        historyList.adapter = HistAdapter(items)
        emptyText.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
    }

    private inner class HistAdapter(val items: List<Scan>) :
        ArrayAdapter<Scan>(this@MainActivity, 0, items) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: LayoutInflater.from(this@MainActivity)
                .inflate(R.layout.item_history, parent, false)
            val s = items[position]
            v.findViewById<TextView>(R.id.itemValue).text = display(s.value)
            v.findViewById<TextView>(R.id.itemSub).text = s.tag + " · " +
                DateUtils.getRelativeTimeSpanString(
                    s.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS
                )
            return v
        }
    }

    private fun loadHistory(): MutableList<Scan> {
        val out = mutableListOf<Scan>()
        try {
            val arr = JSONArray(prefs.getString("h", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(Scan(o.getString("v"), o.getString("t"), o.getLong("m")))
            }
        } catch (e: Exception) { }
        return out
    }

    private fun addHistory(s: Scan) {
        val list = loadHistory()
        list.removeAll { it.value == s.value }
        list.add(0, s)
        while (list.size > 50) list.removeAt(list.size - 1)
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("v", it.value).put("t", it.tag).put("m", it.time))
        }
        prefs.edit().putString("h", arr.toString()).apply()
    }

    // ---- helpers ----
    private fun classify(v: String): Kind {
        val t = v.trim()
        val l = t.lowercase()
        return when {
            l.startsWith("http://") || l.startsWith("https://") -> Kind("Website", "Open Link", t)
            l.startsWith("tel:") -> Kind("Phone", "Call", t)
            l.startsWith("mailto:") -> Kind("Email", "Send Email", t)
            l.startsWith("matmsg:") -> Kind("Email", null, null)
            l.startsWith("geo:") -> Kind("Location", "Open Map", t)
            l.startsWith("sms:") || l.startsWith("smsto:") -> Kind("Message", "Send Message", t)
            l.startsWith("wifi:") -> Kind("Wi-Fi", null, null)
            l.startsWith("begin:vcard") -> Kind("Contact", null, null)
            l.length in 8..14 && l.all { it.isDigit() } ->
                Kind("Product", "Search Online", "https://www.google.com/search?q=" + Uri.encode(t))
            else -> Kind("Text", null, null)
        }
    }

    private fun display(v: String): String {
        if (!v.startsWith("WIFI:", ignoreCase = true)) return v
        fun f(k: String) = Regex("(?:WIFI:|;)$k:([^;]*)", RegexOption.IGNORE_CASE)
            .find(v)?.groupValues?.get(1) ?: ""
        val pass = f("P")
        return "Network: " + f("S") + if (pass.isNotEmpty()) "\nPassword: $pass" else ""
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

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        tone?.release()
        scanner.close()
        executor.shutdown()
    }
}

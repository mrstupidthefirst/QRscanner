package com.example.qrscanner

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.animation.Animation
import android.view.animation.TranslateAnimation
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.example.qrscanner.databinding.ActivityMainBinding
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import okhttp3.OkHttpClient
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraExecutor: ExecutorService

    @Volatile
    private var isScanning = true

    // Server Configuration
    private val myPcIp = "192.168.11.107"
    private val serverIp = if (isEmulator()) "10.0.2.2" else myPcIp 
    private val baseUrl = "http://$serverIp:5001/"

    private val apiService by lazy {
        val okHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()

        Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ApiService::class.java)
    }

    private fun isEmulator(): Boolean {
        return (Build.BRAND.startsWith("generic") && Build.DEVICE.startsWith("generic"))
                || Build.FINGERPRINT.startsWith("generic")
                || Build.MODEL.contains("google_sdk")
                || Build.MODEL.contains("Emulator")
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) startCamera() else finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, binding.root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            requestPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
        cameraExecutor = Executors.newSingleThreadExecutor()

        startScanLineAnimation()

        binding.actionButtonMock.setOnClickListener {
            resetScanner()
        }
    }

    private fun startScanLineAnimation() {
        val animation = TranslateAnimation(
            Animation.RELATIVE_TO_SELF, 0f,
            Animation.RELATIVE_TO_SELF, 0f,
            Animation.RELATIVE_TO_SELF, 0f,
            Animation.ABSOLUTE, 250f * resources.displayMetrics.density 
        )
        animation.duration = 2000
        animation.repeatCount = Animation.INFINITE
        animation.repeatMode = Animation.REVERSE
        binding.scanLine.startAnimation(animation)
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder().build().also { 
                it.setSurfaceProvider(binding.previewView.surfaceProvider) 
            }
            val analyzer = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build().also {
                    it.setAnalyzer(cameraExecutor, QrCodeAnalyzer { qr -> 
                        if(isScanning) { 
                            isScanning = false
                            verifyQr(qr) 
                        } 
                    })
                }
            
            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analyzer)
            } catch(e: Exception) {
                Log.e("Scanner", "Camera binding failed", e)
                binding.statusTextView.text = "Échec du chargement de la caméra"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun verifyQr(qrCode: String) {
        val cleanQr = qrCode.trim() 
        Log.d("SCAN_DEBUG", "Sending code to server: [$cleanQr]")

        runOnUiThread { 
            binding.statusHeader.text = "VÉRIFICATION..."
            binding.statusTextView.text = "Traitement en cours..."
            binding.statusTextView.setTextColor(ContextCompat.getColor(this, R.color.portgate_gold))
        }

        apiService.verifyQr(QrRequest(cleanQr)).enqueue(object : Callback<QrResponse> {
            override fun onResponse(call: Call<QrResponse>, response: Response<QrResponse>) {
                if (response.isSuccessful) {
                    val body = response.body()
                    if (body?.found == true) {
                        if (body.approved == true) {
                            binding.statusHeader.text = "ACCÈS AUTORISÉ"
                            binding.statusTextView.text = "BIENVENUE\n${body.nom_prenom}\nStatut: ${body.statut}"
                            binding.statusTextView.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.scan_success))
                            showFeedback(true)
                        } else {
                            val reason = body.message ?: body.statut ?: "Accès Refusé"
                            binding.statusHeader.text = "ACCÈS REFUSÉ"
                            binding.statusTextView.text = "$reason\n${body.nom_prenom}"
                            binding.statusTextView.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.scan_failure))
                            showFeedback(false)
                        }
                    } else {
                        val errorDetail = body?.message ?: body?.error ?: "Code non reconnu"
                        binding.statusHeader.text = "INCONNU"
                        binding.statusTextView.text = "ACCÈS REFUSÉ\n$errorDetail"
                        binding.statusTextView.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.scan_failure))
                        showFeedback(false)
                    }
                } else {
                    binding.statusHeader.text = "ERREUR SERVEUR"
                    binding.statusTextView.text = "Code d'erreur: ${response.code()}"
                    showFeedback(false)
                }
            }

            override fun onFailure(call: Call<QrResponse>, t: Throwable) {
                binding.statusHeader.text = "ERREUR RÉSEAU"
                binding.statusTextView.text = "Impossible de contacter le serveur"
                binding.statusTextView.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.scan_failure))
                showFeedback(false)
            }
        })
    }

    private fun showFeedback(approved: Boolean) {
        val colorRes = if (approved) R.color.scan_success else R.color.scan_failure
        binding.feedbackOverlay.setBackgroundColor(ContextCompat.getColor(this, colorRes))
        binding.feedbackOverlay.visibility = View.VISIBLE
        binding.feedbackOverlay.alpha = 0.4f
        binding.feedbackOverlay.animate()
            .alpha(0f)
            .setDuration(1500)
            .withEndAction { binding.feedbackOverlay.visibility = View.GONE }
            .start()
    }

    private fun resetScanner() {
        isScanning = true
        binding.statusHeader.text = "STATUT DU SCAN"
        binding.statusTextView.text = "Veuillez aligner le code QR"
        binding.statusTextView.setTextColor(ContextCompat.getColor(this, R.color.portgate_text_primary))
    }

    override fun onDestroy() { 
        super.onDestroy()
        cameraExecutor.shutdown() 
    }

    private class QrCodeAnalyzer(val onDetected: (String) -> Unit) : ImageAnalysis.Analyzer {
        private val scanner = BarcodeScanning.getClient()
        
        @OptIn(ExperimentalGetImage::class)
        override fun analyze(image: ImageProxy) {
            val mediaImage = image.image
            if (mediaImage != null) {
                val inputImage = InputImage.fromMediaImage(mediaImage, image.imageInfo.rotationDegrees)
                scanner.process(inputImage)
                    .addOnSuccessListener { barcodes ->
                        barcodes.firstOrNull()?.rawValue?.let { onDetected(it) }
                    }
                    .addOnCompleteListener { 
                        image.close() 
                    }
            } else {
                image.close()
            }
        }
    }
}

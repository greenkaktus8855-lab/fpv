package com.fpvvision.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Size
import android.view.View
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraInfoUnavailableException
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var glView: FpvGlView
    private lateinit var hud: HudView
    private lateinit var uiLayer: View
    private lateinit var settingsPanel: View
    private lateinit var btnSet: TextView
    private lateinit var btnFx: TextView
    private lateinit var btnFlip: TextView
    private lateinit var btnShutter: View
    private lateinit var flash: View
    private lateinit var permissionPanel: View
    private lateinit var permissionText: TextView
    private lateinit var permissionButton: TextView
    private lateinit var seekIntensity: SeekBar
    private lateinit var seekBrightness: SeekBar
    private lateinit var seekContrast: SeekBar
    private lateinit var valueIntensity: TextView
    private lateinit var valueBrightness: TextView
    private lateinit var valueContrast: TextView

    private val prefs by lazy { getSharedPreferences("fpv_vision", MODE_PRIVATE) }
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private var fxOn = true
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var cameraProvider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    private var cameraPermissionAsked = false

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            cameraPermissionAsked = true
            if (granted) onCameraPermissionGranted() else showPermissionPanel()
        }

    private val storagePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) takePhoto() else toast(R.string.storage_denied)
        }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            preview?.targetRotation = displayRotation()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }
        setContentView(R.layout.activity_main)

        glView = findViewById(R.id.glView)
        hud = findViewById(R.id.hud)
        uiLayer = findViewById(R.id.uiLayer)
        settingsPanel = findViewById(R.id.settingsPanel)
        btnSet = findViewById(R.id.btnSet)
        btnFx = findViewById(R.id.btnFx)
        btnFlip = findViewById(R.id.btnFlip)
        btnShutter = findViewById(R.id.btnShutter)
        flash = findViewById(R.id.flash)
        permissionPanel = findViewById(R.id.permissionPanel)
        permissionText = findViewById(R.id.permissionText)
        permissionButton = findViewById(R.id.permissionButton)
        seekIntensity = findViewById(R.id.seekIntensity)
        seekBrightness = findViewById(R.id.seekBrightness)
        seekContrast = findViewById(R.id.seekContrast)
        valueIntensity = findViewById(R.id.valueIntensity)
        valueBrightness = findViewById(R.id.valueBrightness)
        valueContrast = findViewById(R.id.valueContrast)

        ViewCompat.setOnApplyWindowInsetsListener(uiLayer) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        restorePrefs()
        setupControls()
        applyParams()

        glView.onContextRecreated = { if (cameraProvider != null) bindCamera() }

        if (hasCameraPermission()) {
            startCamera()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        glView.onResume()
        getSystemService(DisplayManager::class.java)?.registerDisplayListener(displayListener, null)
        preview?.targetRotation = displayRotation()
        if (permissionPanel.visibility == View.VISIBLE && hasCameraPermission()) {
            onCameraPermissionGranted()
        }
    }

    override fun onPause() {
        getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(displayListener)
        glView.onPause()
        savePrefs()
        super.onPause()
    }

    override fun onDestroy() {
        ioExecutor.shutdown()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    // ---------- UI ----------

    private fun setupControls() {
        btnSet.isSelected = settingsPanel.visibility == View.VISIBLE
        btnSet.setOnClickListener {
            val show = settingsPanel.visibility != View.VISIBLE
            settingsPanel.visibility = if (show) View.VISIBLE else View.GONE
            btnSet.isSelected = show
        }

        btnFx.setOnClickListener {
            fxOn = !fxOn
            applyParams()
            savePrefs()
        }

        btnFlip.setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                CameraSelector.LENS_FACING_FRONT
            } else {
                CameraSelector.LENS_FACING_BACK
            }
            savePrefs()
            if (cameraProvider != null) bindCamera()
        }

        btnShutter.setOnClickListener { takePhoto() }

        val listener = { applyParams() }
        seekIntensity.onProgress(listener)
        seekBrightness.onProgress(listener)
        seekContrast.onProgress(listener)

        permissionButton.setOnClickListener {
            if (cameraPermissionAsked &&
                !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
            ) {
                openAppSettings()
            } else {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    private fun SeekBar.onProgress(block: () -> Unit) {
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                block()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                savePrefs()
            }
        })
    }

    private fun applyParams() {
        val intensity = seekIntensity.progress / 100f
        val brightness = (seekBrightness.progress - 50) / 100f * 0.8f
        val contrast = 0.5f + seekContrast.progress / 100f

        glView.setParams(fxOn, intensity, brightness, contrast)

        valueIntensity.text = "${seekIntensity.progress}%"
        val brtPercent = (seekBrightness.progress - 50) * 2
        valueBrightness.text = (if (brtPercent > 0) "+" else "") + "$brtPercent"
        valueContrast.text = String.format(Locale.US, "%.2f", contrast)

        btnFx.text = getString(if (fxOn) R.string.btn_fx_on else R.string.btn_fx_off)
        btnFx.isSelected = fxOn

        hud.fxOn = fxOn
        hud.intensityPercent = seekIntensity.progress
        hud.invalidate()
    }

    private fun hideSystemBars() {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun toast(@StringRes id: Int) {
        Toast.makeText(this, id, Toast.LENGTH_SHORT).show()
    }

    // ---------- Настройки ----------

    private fun restorePrefs() {
        fxOn = prefs.getBoolean("fx_on", true)
        lensFacing = prefs.getInt("lens", CameraSelector.LENS_FACING_BACK)
        seekIntensity.progress = prefs.getInt("intensity", 60)
        seekBrightness.progress = prefs.getInt("brightness", 50)
        seekContrast.progress = prefs.getInt("contrast", 50)
    }

    private fun savePrefs() {
        prefs.edit()
            .putBoolean("fx_on", fxOn)
            .putInt("lens", lensFacing)
            .putInt("intensity", seekIntensity.progress)
            .putInt("brightness", seekBrightness.progress)
            .putInt("contrast", seekContrast.progress)
            .apply()
    }

    // ---------- Разрешения ----------

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun showPermissionPanel() {
        val permanentlyDenied = cameraPermissionAsked &&
            !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
        permissionButton.setText(if (permanentlyDenied) R.string.perm_settings else R.string.perm_grant)
        permissionPanel.visibility = View.VISIBLE
    }

    private fun onCameraPermissionGranted() {
        permissionPanel.visibility = View.GONE
        startCamera()
    }

    private fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
        }
        startActivity(intent)
    }

    // ---------- Камера ----------

    private fun startCamera() {
        cameraProvider?.let {
            bindCamera()
            return
        }
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                cameraProvider = future.get()
            } catch (e: Exception) {
                toast(R.string.camera_error)
                return@addListener
            }
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun hasLens(provider: ProcessCameraProvider, facing: Int): Boolean {
        return try {
            provider.hasCamera(CameraSelector.Builder().requireLensFacing(facing).build())
        } catch (e: CameraInfoUnavailableException) {
            false
        }
    }

    private fun bindCamera() {
        val provider = cameraProvider ?: return

        val hasBack = hasLens(provider, CameraSelector.LENS_FACING_BACK)
        val hasFront = hasLens(provider, CameraSelector.LENS_FACING_FRONT)
        if (!hasBack && !hasFront) {
            toast(R.string.no_camera)
            return
        }
        if (lensFacing == CameraSelector.LENS_FACING_BACK && !hasBack) {
            lensFacing = CameraSelector.LENS_FACING_FRONT
        } else if (lensFacing == CameraSelector.LENS_FACING_FRONT && !hasFront) {
            lensFacing = CameraSelector.LENS_FACING_BACK
        }
        btnFlip.visibility = if (hasBack && hasFront) View.VISIBLE else View.GONE

        val resolution = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(
                    Size(1280, 720),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                )
            )
            .build()

        val newPreview = Preview.Builder()
            .setResolutionSelector(resolution)
            .setTargetRotation(displayRotation())
            .build()
        newPreview.setSurfaceProvider(ContextCompat.getMainExecutor(this), glView.surfaceProvider)

        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        try {
            provider.unbindAll()
            glView.setMirror(lensFacing == CameraSelector.LENS_FACING_FRONT)
            provider.bindToLifecycle(this, selector, newPreview)
            preview = newPreview
            hud.cameraLabel = getString(
                if (lensFacing == CameraSelector.LENS_FACING_FRONT) R.string.cam_front
                else R.string.cam_rear
            )
            hud.invalidate()
        } catch (e: Exception) {
            toast(R.string.camera_error)
        }
    }

    @Suppress("DEPRECATION")
    private fun displayRotation(): Int = windowManager.defaultDisplay.rotation

    // ---------- Фото ----------

    private fun takePhoto() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }

        btnShutter.isEnabled = false
        flash.animate().cancel()
        flash.alpha = 0.8f
        flash.animate().alpha(0f).setDuration(200).start()

        val appContext = applicationContext
        glView.capture { frame ->
            ioExecutor.execute {
                val ok = PhotoSaver.save(appContext, frame)
                runOnUiThread {
                    btnShutter.isEnabled = true
                    toast(if (ok) R.string.photo_saved else R.string.photo_failed)
                }
            }
        }
    }
}

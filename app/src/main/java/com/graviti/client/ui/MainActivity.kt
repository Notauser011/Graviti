package com.graviti.client.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.Window
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.graviti.client.R
import com.graviti.client.data.GravitiPrefs
import com.graviti.client.databinding.ActivityMainBinding
import com.graviti.client.databinding.DialogSettingsBinding
import com.graviti.client.pack.PackManager
import com.graviti.client.service.GravitiOverlayService

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: GravitiPrefs
    private var settingsDialog: Dialog? = null
    private var settingsBinding: DialogSettingsBinding? = null

    private val storagePermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        PackManager.syncEnabledPacks(this)
        updateStatusUi()
        refreshSettingsModal()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = GravitiPrefs(this)

        // Auto-restore persistent resource packs on launch
        PackManager.syncEnabledPacks(this)

        setupClicks()
        updateStatusUi()
    }

    override fun onResume() {
        super.onResume()
        binding.starfieldView.resume()
        updateStatusUi()
        refreshSettingsModal()
    }

    override fun onPause() {
        binding.starfieldView.pause()
        super.onPause()
    }

    override fun onDestroy() {
        settingsDialog?.dismiss()
        settingsDialog = null
        super.onDestroy()
    }

    private fun setupClicks() {
        binding.btnLaunch.setOnClickListener {
            animateTap(it)
            handleLaunchClick()
        }

        binding.btnSettings.setOnClickListener {
            animateTap(it)
            showSettingsModal()
        }

        binding.btnOverlayToggle.setOnClickListener {
            animateTap(it)
            toggleOverlayService()
        }

        binding.btnQuickImport.setOnClickListener {
            animateTap(it)
            showQuickImportDialog()
        }

        binding.btnQuickHud.setOnClickListener {
            animateTap(it)
            openHudEditorDirect()
        }
    }

    private fun openHudEditorDirect() {
        if (!hasOverlayPermission()) {
            Toast.makeText(
                this,
                "Grant 'Display Over Other Apps' to edit the HUD.",
                Toast.LENGTH_SHORT
            ).show()
            openOverlayPermissionSettings()
            return
        }
        val intent = Intent(this, GravitiOverlayService::class.java).apply {
            action = GravitiOverlayService.ACTION_OPEN_HUD_EDITOR
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        binding.root.postDelayed({ updateStatusUi() }, 180)
    }

    private fun showQuickImportDialog() {
        val options = arrayOf(
            "Low-Fire (.mcpack)",
            "Fullbright (.mcpack)"
        )
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("1-Tap Import Resource Pack")
            .setItems(options) { _, which ->
                PackManager.exportAndImportMcpack(this, isLowFire = (which == 0))
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun animateTap(view: android.view.View) {
        view.animate()
            .scaleX(0.96f)
            .scaleY(0.96f)
            .setDuration(75)
            .withEndAction {
                view.animate().scaleX(1f).scaleY(1f).setDuration(110).start()
            }
            .start()
    }

    private fun handleLaunchClick() {
        if (!hasOverlayPermission()) {
            Toast.makeText(
                this,
                "Please grant 'Display Over Other Apps' permission first.",
                Toast.LENGTH_LONG
            ).show()
            showSettingsModal()
            return
        }

        // Sync persistent packs right before launching Minecraft
        PackManager.syncEnabledPacks(this)

        // Start lightweight foreground overlay service
        startOverlayService()

        // Launch Minecraft PE
        val launchIntent = packageManager.getLaunchIntentForPackage(MINECRAFT_PACKAGE)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
        } else {
            Toast.makeText(this, R.string.mc_not_installed, Toast.LENGTH_LONG).show()
        }
    }

    private fun toggleOverlayService() {
        if (GravitiOverlayService.isRunning) {
            stopService(Intent(this, GravitiOverlayService::class.java))
            Toast.makeText(this, "Graviti overlay stopped", Toast.LENGTH_SHORT).show()
        } else {
            if (!hasOverlayPermission()) {
                Toast.makeText(
                    this,
                    "Grant 'Display Over Other Apps' to start the overlay.",
                    Toast.LENGTH_SHORT
                ).show()
                openOverlayPermissionSettings()
                return
            }
            startOverlayService()
        }
        binding.root.postDelayed({ updateStatusUi() }, 180)
    }

    private fun startOverlayService() {
        val intent = Intent(this, GravitiOverlayService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        updateStatusUi()
    }

    private fun updateStatusUi() {
        val mcVersion = detectMinecraftVersion()
        val overlayOk = hasOverlayPermission()
        val storageOk = hasStoragePermission()

        val statusText = when {
            mcVersion == null -> "Minecraft PE not found"
            !overlayOk -> "MCPE $mcVersion • Needs Overlay"
            !storageOk -> "MCPE $mcVersion • Needs Storage"
            else -> "MCPE $mcVersion • Ready"
        }

        binding.tvStatusText.text = statusText
        val allGood = mcVersion != null && overlayOk && storageOk
        binding.statusPill.setBackgroundResource(
            if (allGood) R.drawable.bg_pill_ok else R.drawable.bg_pill_warn
        )

        binding.tvOverlayToggle.text =
            if (GravitiOverlayService.isRunning) "Stop Overlay" else "Start Overlay Only"

        binding.tvFooterInfo.text = if (GravitiOverlayService.isRunning) {
            "Graviti v1.1 • Overlay Active • arm64-v8a"
        } else {
            "Graviti v1.1 • Android 8.0+ • arm64-v8a"
        }
    }

    private fun showSettingsModal() {
        val dialog = Dialog(this, R.style.Theme_Graviti_Dialog)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val sb = DialogSettingsBinding.inflate(LayoutInflater.from(this))
        settingsBinding = sb
        settingsDialog = dialog

        dialog.setContentView(sb.root)
        dialog.window?.apply {
            setGravity(Gravity.CENTER)
            val width = (resources.displayMetrics.widthPixels * 0.92f).toInt().coerceAtMost(dp(560))
            setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        sb.etProxyIp.setText(prefs.proxyIp)
        sb.etProxyPort.setText(prefs.proxyPort)
        sb.swWelcomeToast.isChecked = prefs.welcomeToastEnabled
        sb.swExternalAutoSync.isChecked = prefs.externalAutoSyncEnabled
        sb.swExternalAutoSync.setOnCheckedChangeListener { _, checked ->
            prefs.externalAutoSyncEnabled = checked
        }

        sb.btnCloseSettings.setOnClickListener { dialog.dismiss() }

        sb.btnPermOverlay.setOnClickListener { openOverlayPermissionSettings() }
        sb.btnPermStorage.setOnClickListener { requestStoragePermission() }
        sb.btnPermBattery.setOnClickListener { openBatteryOptimizationSettings() }

        sb.btnSyncPacks.setOnClickListener {
            val result = PackManager.syncEnabledPacks(this)
            sb.tvPackStatus.text = result.message
            Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
        }

        sb.btnImportLowFire.setOnClickListener {
            PackManager.exportAndImportMcpack(this, isLowFire = true)
        }

        sb.btnImportFullbright.setOnClickListener {
            PackManager.exportAndImportMcpack(this, isLowFire = false)
        }

        sb.btnSaveSettings.setOnClickListener {
            prefs.proxyIp = sb.etProxyIp.text?.toString() ?: ""
            prefs.proxyPort = sb.etProxyPort.text?.toString().orEmpty().ifBlank { "19132" }
            prefs.welcomeToastEnabled = sb.swWelcomeToast.isChecked
            Toast.makeText(this, "Settings saved", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        dialog.setOnDismissListener {
            settingsBinding = null
            settingsDialog = null
        }

        refreshSettingsModal()
        dialog.show()
    }

    private fun refreshSettingsModal() {
        val sb = settingsBinding ?: return

        val overlayOk = hasOverlayPermission()
        sb.btnPermOverlay.text = if (overlayOk) getString(R.string.btn_granted) else getString(R.string.btn_grant)
        sb.btnPermOverlay.setBackgroundResource(if (overlayOk) R.drawable.bg_pill_ok else R.drawable.bg_btn_secondary)
        sb.tvPermOverlayStatus.text = if (overlayOk) "Granted — floating orb & HUD ready" else "Required for floating orb & ClickGUI"

        val storageOk = hasStoragePermission()
        sb.btnPermStorage.text = if (storageOk) getString(R.string.btn_granted) else getString(R.string.btn_grant)
        sb.btnPermStorage.setBackgroundResource(if (storageOk) R.drawable.bg_pill_ok else R.drawable.bg_btn_secondary)
        sb.tvPermStorageStatus.text = if (storageOk) "Granted — external packs enabled" else "Needed to sync persistent resource packs"

        val batteryOk = isIgnoringBatteryOptimizations()
        sb.btnPermBattery.text = if (batteryOk) getString(R.string.btn_granted) else getString(R.string.btn_grant)
        sb.btnPermBattery.setBackgroundResource(if (batteryOk) R.drawable.bg_pill_ok else R.drawable.bg_btn_secondary)
        sb.tvPermBatteryStatus.text = if (batteryOk) "Unrestricted — safe on ColorOS" else "Recommended for OPPO / ColorOS"

        val mojang = PackManager.resolveMojangDir()
        sb.tvPackStatus.text = if (mojang != null) {
            "Detected: ${mojang.absolutePath}"
        } else {
            "com.mojang folder not found on External Storage."
        }
    }

    private fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(this)

    private fun hasStoragePermission(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return true
        val readOk = ContextCompat.checkSelfPermission(
            this, Manifest.permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
        val writeOk = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return readOk && writeOk
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun openOverlayPermissionSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    private fun requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(this, "Android 13+ uses .mcpack import fallback.", Toast.LENGTH_SHORT).show()
            return
        }
        val perms = mutableListOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        storagePermLauncher.launch(perms.toTypedArray())
    }

    @SuppressLint("BatteryLife")
    private fun openBatteryOptimizationSettings() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun detectMinecraftVersion(): String? {
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(
                    MINECRAFT_PACKAGE,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(MINECRAFT_PACKAGE, 0)
            }
            info.versionName ?: "Installed"
        } catch (_: Exception) {
            null
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val MINECRAFT_PACKAGE = "com.mojang.minecraftpe"
    }
}

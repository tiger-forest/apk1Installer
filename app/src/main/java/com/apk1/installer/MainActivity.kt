package com.apk1.installer

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.apk1.installer.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var currentApk: StagedApkInfo? = null
    private var pendingInstallAfterPermission = false

    private val prefs by lazy {
        getSharedPreferences("apk1_installer_prefs", MODE_PRIVATE)
    }

    private val pickFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            loadApkUri(uri, fromExternalIntent = false)
        }
    }

    private val unknownSourcesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        updatePermissionBanner()
        if (pendingInstallAfterPermission && packageManager.canRequestPackageInstalls()) {
            pendingInstallAfterPermission = false
            currentApk?.let { launchSystemInstaller(it) }
        } else {
            pendingInstallAfterPermission = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applySystemBarInsets()
        setupControls()
        updatePermissionBanner()
        refreshCacheSize()

        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        updatePermissionBanner()
        refreshCacheSize()
    }

    private fun applySystemBarInsets() {
        val basePaddingTop = binding.rootScroll.paddingTop
        val basePaddingBottom = binding.rootScroll.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootScroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                view.paddingLeft,
                basePaddingTop + bars.top,
                view.paddingRight,
                basePaddingBottom + bars.bottom
            )
            insets
        }
    }

    private fun setupControls() {
        val autoInstall = prefs.getBoolean(KEY_AUTO_INSTALL, true)
        binding.switchAutoInstall.isChecked = autoInstall
        binding.switchAutoInstall.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean(KEY_AUTO_INSTALL, isChecked).apply()
        }

        binding.btnGrantPermission.setOnClickListener {
            openUnknownSourcesSettings(autoInstallOnReturn = false)
        }

        binding.btnPickFile.setOnClickListener {
            pickFileLauncher.launch(arrayOf("*/*"))
        }

        binding.btnRepick.setOnClickListener {
            pickFileLauncher.launch(arrayOf("*/*"))
        }

        binding.btnInstall.setOnClickListener {
            currentApk?.let { launchSystemInstaller(it) }
        }

        binding.btnClearCache.setOnClickListener {
            ApkStagingManager.clearCache(this)
            currentApk = null
            showEmptyState()
            refreshCacheSize()
            Toast.makeText(this, R.string.cache_cleared, Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> getParcelableStreamUri(intent)
            else -> null
        }
        if (uri != null) {
            loadApkUri(uri, fromExternalIntent = true)
        }
    }

    private fun getParcelableStreamUri(intent: Intent): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
    }

    private fun loadApkUri(uri: Uri, fromExternalIntent: Boolean) {
        showLoadingState()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                ApkStagingManager.stageAndInspect(this@MainActivity, uri)
            }
            refreshCacheSize()
            result.onSuccess { info ->
                currentApk = info
                showApkInfo(info)
                if (fromExternalIntent && binding.switchAutoInstall.isChecked) {
                    launchSystemInstaller(info)
                }
            }.onFailure { err ->
                currentApk = null
                showEmptyState()
                val msg = err.message ?: err.javaClass.simpleName
                Toast.makeText(
                    this@MainActivity,
                    getString(R.string.read_error, msg),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun launchSystemInstaller(info: StagedApkInfo) {
        if (!packageManager.canRequestPackageInstalls()) {
            pendingInstallAfterPermission = true
            openUnknownSourcesSettings(autoInstallOnReturn = true)
            return
        }
        runCatching {
            val installIntent = ApkStagingManager.buildInstallIntent(this, info.apkFile)
            startActivity(installIntent)
        }.onFailure { err ->
            Toast.makeText(
                this,
                getString(R.string.install_error, err.message ?: "未知错误"),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun openUnknownSourcesSettings(autoInstallOnReturn: Boolean) {
        pendingInstallAfterPermission = autoInstallOnReturn
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:$packageName")
        )
        unknownSourcesLauncher.launch(intent)
    }

    private fun updatePermissionBanner() {
        val granted = packageManager.canRequestPackageInstalls()
        binding.cardPermission.visibility = if (granted) View.GONE else View.VISIBLE
    }

    private fun refreshCacheSize() {
        val size = ApkStagingManager.getCacheSizeBytes(this)
        binding.tvCacheSize.text = getString(
            R.string.cache_size_format,
            ApkStagingManager.formatFileSize(size)
        )
    }

    private fun showEmptyState() {
        binding.cardEmpty.visibility = View.VISIBLE
        binding.cardLoading.visibility = View.GONE
        binding.cardApkInfo.visibility = View.GONE
    }

    private fun showLoadingState() {
        binding.cardEmpty.visibility = View.GONE
        binding.cardLoading.visibility = View.VISIBLE
        binding.cardApkInfo.visibility = View.GONE
    }

    private fun showApkInfo(info: StagedApkInfo) {
        binding.cardEmpty.visibility = View.GONE
        binding.cardLoading.visibility = View.GONE
        binding.cardApkInfo.visibility = View.VISIBLE

        if (info.icon != null) {
            binding.ivAppIcon.setImageDrawable(info.icon)
        } else {
            binding.ivAppIcon.setImageResource(R.mipmap.ic_launcher)
        }
        binding.tvAppName.text = info.appName
        binding.tvPackageName.text = info.packageName
        binding.tvInstallBadge.text = if (info.installedVersionName != null) {
            "覆盖更新（当前已装 ${info.installedVersionName}）"
        } else {
            "全新安装"
        }
        binding.tvVersionInfo.text = "版本：${info.versionName} (${info.versionCode})  ·  大小：${
            ApkStagingManager.formatFileSize(info.fileSizeBytes)
        }"
        binding.tvSourceName.text = "原文件：${info.originalDisplayName}"
    }

    companion object {
        private const val KEY_AUTO_INSTALL = "auto_install_on_open"
    }
}

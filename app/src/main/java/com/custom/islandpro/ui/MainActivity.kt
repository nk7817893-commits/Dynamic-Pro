package com.custom.islandpro.ui

import android.Manifest
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import com.custom.islandpro.R
import com.custom.islandpro.data.IslandPrefs
import com.custom.islandpro.databinding.ActivityMainBinding
import com.custom.islandpro.state.IslandStateManager
import com.custom.islandpro.state.NotificationItem
import com.custom.islandpro.util.IslandUtils
import com.google.android.material.slider.Slider
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: IslandPrefs
    private lateinit var appsAdapter: AllowedAppsAdapter

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private var allInstalledApps: List<InstalledAppItem> = emptyList()
    private var appsLoaded = false
    private var currentSearchQuery = ""
    private var showSelectedOnly = false

    private val runtimePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshPermissionStatuses()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = IslandPrefs(this)
        prefs.ensureDefaultAppsInitialized(this)

        setupNavigation()
        setupPermissionButtons()
        setupSlidersAndActions()
        setupAllowedAppsScreen()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionStatuses()
        if (appsLoaded) {
            syncAllowedFlagsFromPrefs()
        }
    }

    override fun onPause() {
        super.onPause()
        IslandStateManager.clearGeometryPreview()
    }

    override fun onDestroy() {
        super.onDestroy()
        bgExecutor.shutdownNow()
    }

    private fun setupNavigation() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.menu_dashboard -> {
                    binding.dashboardContainer.visibility = View.VISIBLE
                    binding.allowedAppsContainer.visibility = View.GONE
                    true
                }

                R.id.menu_allowed_apps -> {
                    binding.dashboardContainer.visibility = View.GONE
                    binding.allowedAppsContainer.visibility = View.VISIBLE
                    if (!appsLoaded) {
                        loadInstalledAppsOffline()
                    }
                    true
                }

                else -> false
            }
        }
    }

    private fun setupPermissionButtons() {
        binding.btnAccessibility.setOnClickListener {
            IslandUtils.openAccessibilitySettings(this)
        }
        binding.btnNotificationAccess.setOnClickListener {
            IslandUtils.openNotificationListenerSettings(this)
        }
        binding.btnBatteryOpt.setOnClickListener {
            IslandUtils.requestIgnoreBatteryOptimization(this)
        }
        binding.btnAutostart.setOnClickListener {
            IslandUtils.openMiuiHyperOsAutostart(this)
        }
        binding.btnRuntimePerms.setOnClickListener {
            requestNeededRuntimePermissions()
        }
    }

    private fun refreshPermissionStatuses() {
        val accEnabled = IslandUtils.isAccessibilityServiceEnabled(this)
        binding.btnAccessibility.text = getString(
            if (accEnabled) R.string.btn_enabled else R.string.btn_enable
        )
        binding.btnAccessibility.isEnabled = !accEnabled
        binding.tvAccessibilityStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (accEnabled) R.color.secondary_accent else R.color.text_secondary
            )
        )

        val notifEnabled = IslandUtils.isNotificationListenerEnabled(this)
        binding.btnNotificationAccess.text = getString(
            if (notifEnabled) R.string.btn_enabled else R.string.btn_enable
        )
        binding.btnNotificationAccess.isEnabled = !notifEnabled
        binding.tvNotificationStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (notifEnabled) R.color.secondary_accent else R.color.text_secondary
            )
        )

        val batteryIgnored = IslandUtils.isIgnoringBatteryOptimizations(this)
        binding.btnBatteryOpt.text = getString(
            if (batteryIgnored) R.string.btn_enabled else R.string.btn_enable
        )
        binding.btnBatteryOpt.isEnabled = !batteryIgnored
        binding.tvBatteryStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (batteryIgnored) R.color.secondary_accent else R.color.text_secondary
            )
        )

        val runtimeGranted = hasAllRuntimePermissions()
        binding.btnRuntimePerms.text = getString(
            if (runtimeGranted) R.string.btn_enabled else R.string.btn_grant
        )
        binding.btnRuntimePerms.isEnabled = !runtimeGranted
        binding.tvRuntimeStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (runtimeGranted) R.color.secondary_accent else R.color.text_secondary
            )
        )
    }

    private fun hasAllRuntimePermissions(): Boolean {
        val phoneGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        val postNotifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return phoneGranted && postNotifGranted
    }

    private fun requestNeededRuntimePermissions() {
        val missing = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.READ_PHONE_STATE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (missing.isNotEmpty()) {
            runtimePermissionLauncher.launch(missing.toTypedArray())
        } else {
            refreshPermissionStatuses()
        }
    }

    private fun setupSlidersAndActions() {
        syncSliderViewsFromPrefs()

        binding.sliderDuration.addOnChangeListener(Slider.OnChangeListener { _, value, fromUser ->
            if (!fromUser) return@OnChangeListener
            val sec = value.roundToInt().coerceIn(5, 60)
            prefs.notificationDurationSec = sec
            binding.tvDurationValue.text = "${sec}s"
        })

        binding.sliderXOffset.addOnChangeListener(Slider.OnChangeListener { _, value, fromUser ->
            if (!fromUser) return@OnChangeListener
            prefs.xOffsetDp = value
            binding.tvXOffsetValue.text = "${value.roundToInt()} dp"
            IslandStateManager.pulseGeometryPreview()
        })

        binding.sliderYOffset.addOnChangeListener(Slider.OnChangeListener { _, value, fromUser ->
            if (!fromUser) return@OnChangeListener
            prefs.yOffsetDp = value
            binding.tvYOffsetValue.text = "${value.roundToInt()} dp"
            IslandStateManager.pulseGeometryPreview()
        })

        binding.sliderWidth.addOnChangeListener(Slider.OnChangeListener { _, value, fromUser ->
            if (!fromUser) return@OnChangeListener
            prefs.pillWidthDp = value
            binding.tvWidthValue.text = "${value.roundToInt()} dp"
            IslandStateManager.pulseGeometryPreview()
        })

        binding.sliderHeight.addOnChangeListener(Slider.OnChangeListener { _, value, fromUser ->
            if (!fromUser) return@OnChangeListener
            prefs.pillHeightDp = value
            binding.tvHeightValue.text = "${value.roundToInt()} dp"
            IslandStateManager.pulseGeometryPreview()
        })

        binding.btnResetGeometry.setOnClickListener {
            prefs.resetGeometry()
            syncSliderViewsFromPrefs()
            IslandStateManager.pulseGeometryPreview()
        }

        binding.btnTestNotification.setOnClickListener {
            if (!IslandUtils.isAccessibilityServiceEnabled(this)) {
                Toast.makeText(
                    this,
                    "Enable Accessibility Overlay first to display the Dynamic Island.",
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }

            val launchIntent = Intent(this, MainActivity::class.java)
            val contentIntent = PendingIntent.getActivity(
                this,
                0,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val iconDrawable = runCatching { packageManager.getApplicationIcon(packageName) }.getOrNull()
            val testItem = NotificationItem(
                key = "offline_test_${System.currentTimeMillis()}",
                packageName = packageName,
                appName = getString(R.string.app_name),
                title = getString(R.string.test_notif_title),
                text = getString(R.string.test_notif_text),
                appIcon = IslandUtils.drawableToBitmap(iconDrawable, 96),
                timestampMs = System.currentTimeMillis(),
                contentIntent = contentIntent
            )
            IslandStateManager.showNotification(testItem, prefs.notificationDurationSec)
        }
    }

    private fun syncSliderViewsFromPrefs() {
        val duration = prefs.notificationDurationSec
        binding.sliderDuration.value = duration.toFloat()
        binding.tvDurationValue.text = "${duration}s"

        val x = prefs.xOffsetDp
        binding.sliderXOffset.value = x
        binding.tvXOffsetValue.text = "${x.roundToInt()} dp"

        val y = prefs.yOffsetDp
        binding.sliderYOffset.value = y
        binding.tvYOffsetValue.text = "${y.roundToInt()} dp"

        val w = prefs.pillWidthDp
        binding.sliderWidth.value = w
        binding.tvWidthValue.text = "${w.roundToInt()} dp"

        val h = prefs.pillHeightDp
        binding.sliderHeight.value = h
        binding.tvHeightValue.text = "${h.roundToInt()} dp"
    }

    private fun setupAllowedAppsScreen() {
        appsAdapter = AllowedAppsAdapter { pkg, allowed ->
            prefs.setAppAllowed(pkg, allowed)
            allInstalledApps = allInstalledApps.map {
                if (it.packageName == pkg) it.copy(isAllowed = allowed) else it
            }
            applyAppsFilter()
        }

        binding.rvAllowedApps.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = appsAdapter
            itemAnimator = null
        }

        binding.etAppSearch.doAfterTextChanged { text ->
            currentSearchQuery = text?.toString()?.trim().orEmpty()
            applyAppsFilter()
        }

        binding.chipFilterSelected.setOnCheckedChangeListener { _, isChecked ->
            showSelectedOnly = isChecked
            applyAppsFilter()
        }

        binding.chipEnableCommon.setOnClickListener {
            val common = prefs.findCommonInstalledPackages(this)
            val updated = prefs.getAllowedPackages().toMutableSet().apply { addAll(common) }
            prefs.setAllowedPackages(updated)
            syncAllowedFlagsFromPrefs()
        }

        binding.chipClearAll.setOnClickListener {
            prefs.setAllowedPackages(emptySet())
            syncAllowedFlagsFromPrefs()
        }
    }

    private fun loadInstalledAppsOffline() {
        binding.loadingAppsLayout.visibility = View.VISIBLE
        binding.tvEmptyApps.visibility = View.GONE

        bgExecutor.execute {
            val pm = packageManager
            val allowed = prefs.getAllowedPackages()
            val apps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
            }

            val items = apps.mapNotNull { info ->
                if (info.packageName == packageName) return@mapNotNull null
                val hasLauncher = pm.getLaunchIntentForPackage(info.packageName) != null
                val isCoreComms = CORE_TELECOM_OR_SMS.contains(info.packageName)
                if (!hasLauncher && !isCoreComms) return@mapNotNull null

                val label = pm.getApplicationLabel(info).toString()
                val icon = runCatching { pm.getApplicationIcon(info) }.getOrNull()
                InstalledAppItem(
                    packageName = info.packageName,
                    appName = label,
                    icon = icon,
                    isAllowed = allowed.contains(info.packageName)
                )
            }.sortedWith(
                compareByDescending<InstalledAppItem> { it.isAllowed }
                    .thenBy { it.appName.lowercase() }
            )

            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                allInstalledApps = items
                appsLoaded = true
                binding.loadingAppsLayout.visibility = View.GONE
                applyAppsFilter()
            }
        }
    }

    private fun syncAllowedFlagsFromPrefs() {
        val allowed = prefs.getAllowedPackages()
        allInstalledApps = allInstalledApps.map {
            it.copy(isAllowed = allowed.contains(it.packageName))
        }
        applyAppsFilter()
    }

    private fun applyAppsFilter() {
        val query = currentSearchQuery.lowercase()
        val filtered = allInstalledApps.filter { item ->
            val matchesQuery = query.isEmpty() ||
                item.appName.lowercase().contains(query) ||
                item.packageName.lowercase().contains(query)
            val matchesToggle = !showSelectedOnly || item.isAllowed
            matchesQuery && matchesToggle
        }

        appsAdapter.submitList(filtered)
        binding.tvEmptyApps.visibility = if (appsLoaded && filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    companion object {
        private val CORE_TELECOM_OR_SMS = setOf(
            "com.android.incallui",
            "com.android.server.telecom",
            "com.android.dialer",
            "com.google.android.dialer",
            "com.android.mms"
        )
    }
}

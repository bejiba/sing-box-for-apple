package com.zsheep.box

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.zsheep.box.service.VpnController
import com.zsheep.box.ui.navigation.AppNavHost
import com.zsheep.box.ui.theme.SingBoxTheme
import com.zsheep.box.ui.viewmodel.DashboardRuntimeHolder

class MainActivity : ComponentActivity() {
    private lateinit var runtime: DashboardRuntimeHolder

    private val vpnConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            VpnController.startPrepared(this)
        }
    }

    private val notificationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ ->
        launchVpnToggle()
    }

    private val locationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ -> }

    private val phoneStatePermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ -> }

    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_RESUME -> runtime.onForegroundResume()
            Lifecycle.Event.ON_STOP -> runtime.onBackgroundStop()
            else -> Unit
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        runtime = DashboardRuntimeHolder.getInstance(this)
        lifecycle.addObserver(lifecycleObserver)

        if (intent?.getBooleanExtra(EXTRA_REQUEST_START_VPN, false) == true) {
            handleVpnToggleRequest()
        }

        setContent {
            SingBoxTheme {
                AppNavHost(
                    runtime = runtime,
                    onToggleVpn = { handleVpnToggleRequest() },
                    onRequestLocationPermission = { requestFineLocationPermission() },
                    onRequestPhoneStatePermission = { requestPhoneStatePermission() },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_REQUEST_START_VPN, false)) {
            handleVpnToggleRequest()
        }
    }

    override fun onDestroy() {
        lifecycle.removeObserver(lifecycleObserver)
        super.onDestroy()
    }

    private fun handleVpnToggleRequest() {
        if (!VpnController.status.value.isConnectedOrBusy &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        launchVpnToggle()
    }

    private fun launchVpnToggle() {
        val consentIntent = VpnController.toggle(this)
        if (consentIntent != null) {
            vpnConsentLauncher.launch(consentIntent)
        }
    }

    private fun requestFineLocationPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            locationPermLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    private fun requestPhoneStatePermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            phoneStatePermLauncher.launch(Manifest.permission.READ_PHONE_STATE)
        }
    }

    companion object {
        const val EXTRA_REQUEST_START_VPN = "extra_request_start_vpn"
    }
}

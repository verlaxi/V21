package com.v21.dema.vpn

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

class V21ToggleActivity : ComponentActivity() {

    private var pendingNode: VlessNode? = null

    private val vpnPermLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            pendingNode?.let { node ->
                V21TileService.startServiceViaIntent(this)
                pulseFeedback("V21 // TRENCH: ${node.name}")
            }
        } else {
            Toast.makeText(this, "V21: Разрешение VPN отклонено", Toast.LENGTH_SHORT).show()
        }
        pendingNode = null
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val current = V21State.state.value
        if (current.isConnected || current.isConnecting) {
            V21TileService.startServiceViaIntent(this)
            pulseFeedback("V21 // DEMA: Отключено")
            finish()
            return
        }

        val node = resolveNode()
        if (node == null) {
            Toast.makeText(this, "V21: Нет активного узла", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            pendingNode = node
            vpnPermLauncher.launch(prepareIntent)
        } else {
            V21TileService.startServiceViaIntent(this)
            pulseFeedback("V21 // TRENCH: ${node.name}")
            finish()
        }
    }

    private fun resolveNode(): VlessNode? {
        val stateNode = V21State.state.value.activeNode
        if (stateNode != null) return stateNode

        val towers = V21Storage.loadTowers(this)
        val activeIdx = V21Storage.getActiveTower(this)
        return towers.getOrNull(activeIdx) ?: towers.firstOrNull { it != null }
    }

    private fun pulseFeedback(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(
                    VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE)
                )
            } else {
                @Suppress("DEPRECATION")
                val vib = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vib.vibrate(
                        VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    vib.vibrate(45L)
                }
            }
        } catch (_: Throwable) {
        }
    }
}
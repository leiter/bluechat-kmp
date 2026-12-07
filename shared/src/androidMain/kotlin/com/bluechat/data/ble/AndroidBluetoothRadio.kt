package com.bluechat.data.ble

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import com.bluechat.domain.model.RadioState
import com.bluechat.domain.repository.BluetoothRadio
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The adapter's on/off state from `ACTION_STATE_CHANGED`, registered for the life of the
 * process. This is the broadcast the GATT server already depended on (defect #17); now the
 * server and everything else read it from here.
 *
 * Permission is not tracked: Android has no broadcast for it. A scan without permission still
 * reports that itself (`describeScanFailure`).
 */
class AndroidBluetoothRadio(context: Context) : BluetoothRadio {

    private val adapter: BluetoothAdapter? =
        context.getSystemService(BluetoothManager::class.java)?.adapter

    private val supported = adapter != null &&
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)

    private val _state = MutableStateFlow(currentState())
    override val state: StateFlow<RadioState> = _state.asStateFlow()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            _state.value = when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                // TURNING_OFF counts as off: the stack is already tearing everything down.
                BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> RadioState.Off
                BluetoothAdapter.STATE_ON -> RadioState.On
                else -> return // TURNING_ON: wait for ON
            }
        }
    }

    init {
        if (supported) {
            val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        }
    }

    private fun currentState(): RadioState {
        if (!supported) return RadioState.Unsupported
        // isEnabled needs no runtime permission; guarded anyway, since a vendor that thinks
        // otherwise would otherwise crash the app at start.
        return when (runCatching { adapter!!.isEnabled }.getOrNull()) {
            true -> RadioState.On
            false -> RadioState.Off
            null -> RadioState.Unknown
        }
    }
}

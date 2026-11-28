package moe.gbxin.saltreader.ui.components

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import moe.gbxin.saltreader.R

@Volatile
private var lastKnownBatteryStatus = BatteryStatus(0, false)

/** Quiet battery read-out for the lower-left reader corner. */
@Composable
internal fun BatteryIndicator(
    textSizeSp: Int,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val filter = remember { IntentFilter(Intent.ACTION_BATTERY_CHANGED) }
    // 复用进程内上次电量，避免每次显隐工具栏都在组合期同步发 Binder IPC。
    var status by remember { mutableStateOf(lastKnownBatteryStatus) }
    DisposableEffect(context, lifecycleOwner, filter) {
        var registered = false
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                batteryStatus(intent)?.let { next ->
                    lastKnownBatteryStatus = next
                    status = next
                }
            }
        }
        fun register() {
            if (registered) return
            val sticky = ContextCompat.registerReceiver(
                context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            batteryStatus(sticky)?.let { next ->
                lastKnownBatteryStatus = next
                status = next
            }
            registered = true
        }
        fun unregister() {
            if (!registered) return
            runCatching { context.unregisterReceiver(receiver) }
            registered = false
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> register()
                Lifecycle.Event.ON_STOP -> unregister()
                else -> Unit
            }
        }
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            register()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            unregister()
        }
    }

    // Material Symbols: battery_android_0..6 / battery_android_full / battery_android_bolt。
    // 充电中显示 bolt；满电（100%）显示实心 full；0% 显示空电池；其余按六档显示 1..6。
    val icon = when {
        status.charging -> R.drawable.battery_android_bolt
        status.percent >= 100 -> R.drawable.battery_android_full
        status.percent <= 0 -> R.drawable.battery_android_0
        else -> when (status.percent) {
            in 1..16 -> R.drawable.battery_android_1
            in 17..33 -> R.drawable.battery_android_2
            in 34..50 -> R.drawable.battery_android_3
            in 51..66 -> R.drawable.battery_android_4
            in 67..83 -> R.drawable.battery_android_5
            else -> R.drawable.battery_android_6
        }
    }
    // The battery glyph fills 0.5625 of the 960-unit viewport height (the old frame set used 0.5),
    // so 1.33x the text size keeps the same visible glyph height as before, at roughly cap height.
    val iconSize = with(LocalDensity.current) { (textSizeSp.sp * 1.33f).toDp() }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        // Material Symbols 的电池字形本身是宽扁的（约 800x540 / 960），用方形 Box 会显得偏窄。
        // 高度按文字大小等比，宽度放大到 1.25 倍，让电池看起来更接近真实比例。
        Image(
            painter = painterResource(icon),
            contentDescription = null,
            colorFilter = ColorFilter.tint(color),
            contentScale = ContentScale.FillBounds,
            modifier = Modifier
                .width(iconSize * 1.25f)
                .height(iconSize),
        )
        Spacer(Modifier.width(3.dp))
        Text(
            stringResource(R.string.reader_percent, status.percent),
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = textSizeSp.sp,
                fontFeatureSettings = "tnum",
            ),
            color = color,
        )
    }
}

private data class BatteryStatus(val percent: Int, val charging: Boolean)

private fun batteryStatus(intent: Intent?): BatteryStatus? {
    if (intent == null) return null
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    if (level < 0 || scale <= 0) return null
    val chargeState = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
    return BatteryStatus(
        percent = (level * 100 / scale).coerceIn(0, 100),
        charging = chargeState == BatteryManager.BATTERY_STATUS_CHARGING ||
            chargeState == BatteryManager.BATTERY_STATUS_FULL,
    )
}

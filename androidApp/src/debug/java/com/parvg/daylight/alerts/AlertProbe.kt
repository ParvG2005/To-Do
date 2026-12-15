package com.parvg.daylight.alerts

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import daylight.core.*
import daylight.store.SqlAlarmLedger
import daylight.store.openLockedStore
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/** Shell-only receiver in the debug manifest. No user content is ever logged. */
class AlertProbe : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val store = openLockedStore(app)
                val seconds = intent.getIntExtra("seconds", 0)
                if (seconds in 1..86400) {
                    val fire = System.currentTimeMillis() + seconds * 1000L
                    val cmd = CreateTask("Android alert test", alerts = listOf(Alert(epochMillis = fire, zone = "UTC")))
                    val success = codec.parseToJsonElement(store.execute(codec.encodeToString<Command>(cmd)))
                        .jsonObject["ok"]?.jsonPrimitive?.boolean
                    Log.i("DaylightAlerts", "probe seed=$success fireAt=$fire")
                }
                DaylightAlerts.update(app)
                val rows = SqlAlarmLedger(store).pending()
                val report = "probe allowed=${DaylightAlerts.state.value.allowed} grant=${app.service<AlarmManager>().canScheduleExactAlarms()} " +
                    "pending=${rows.size} exact=${rows.count { it.exact }} first=${rows.firstOrNull()?.fireAt}"
                Log.i("DaylightAlerts", report)
                result.resultData = report
            } finally { result.finish() }
        }
    }
}

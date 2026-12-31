package com.example.band10nav

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var logView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapsBridgeHelper.ensureChannel(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    100
                )
            }
        }

        val pad = (16 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        statusView = TextView(this).apply {
            textSize = 15f
            setPadding(0, 0, 0, pad)
        }

        val btnAccess = Button(this).apply {
            text = "1. Buka Akses Notifikasi"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }

        val btnTest = Button(this).apply {
            text = "2. Tes Kirim ke Band 10"
            setOnClickListener {
                MapsBridgeHelper.sendToBand(
                    this@MainActivity,
                    "200 m  >> KANAN",
                    "Belok kanan ke Jl. Sudirman\n15 mnt - 6,4 km"
                )
                refreshUi()
            }
        }

        val btnRefresh = Button(this).apply {
            text = "Refresh Status & Log Mentah"
            setOnClickListener { refreshUi() }
        }

        logView = TextView(this).apply {
            textSize = 13f
            setPadding(0, pad, 0, 0)
        }

        container.addView(statusView)
        container.addView(btnAccess)
        container.addView(btnTest)
        container.addView(btnRefresh)
        container.addView(logView)

        setContentView(ScrollView(this).apply { addView(container) })
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private fun refreshUi() {
        val enabled = NotificationManagerCompat
            .getEnabledListenerPackages(this)
            .contains(packageName)

        statusView.text = buildString {
            appendLine("Akses Notifikasi: ${if (enabled) "AKTIF" else "BELUM AKTIF"}")
            appendLine("Terakhir dikirim: ${MapsBridgeHelper.lastSentText}")
        }.trim()

        logView.text = buildString {
            appendLine("Log Mentah Google Maps Terakhir:")
            appendLine("--------------------------------")
            appendLine(MapsBridgeHelper.lastRawLog)
        }.trim()
    }
}


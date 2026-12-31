package com.example.band10nav

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

object MapsBridgeHelper {
    const val CHANNEL_ID = "band10_nav_v1"
    const val MAPS_PACKAGE = "com.google.android.apps.maps"

    @Volatile var lastRawLog: String = "Belum ada notifikasi navigasi Maps."
    @Volatile var lastSentText: String = "-"

    private var lastNotifyId = 1001

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return

        // IMPORTANCE_DEFAULT + tanpa suara/getar di HP agar tetap tenang di saku,
        // namun tetap diteruskan Huawei Health ke Band 10.
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Navigasi Band 10",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Notifikasi ringkas navigasi Google Maps untuk Huawei Band 10"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    fun sendToBand(context: Context, title: String, body: String) {
        ensureChannel(context)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val openMapsIntent = context.packageManager.getLaunchIntentForPackage(MAPS_PACKAGE)
        val pendingIntent = openMapsIntent?.let {
            PendingIntent.getActivity(
                context,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOngoing(false) // Wajib false agar Huawei Health mau meneruskan
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setWhen(System.currentTimeMillis())
            .apply {
                if (pendingIntent != null) setContentIntent(pendingIntent)
            }
            .build()

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // Tukar ID agar Huawei Health menganggap ini notifikasi baru tanpa menumpuk di HP
        val newId = if (lastNotifyId == 1001) 1002 else 1001
        nm.notify(newId, notification)
        nm.cancel(lastNotifyId)
        lastNotifyId = newId

        lastSentText = "$title | $body"
    }

    fun clearActive(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(1001)
        nm.cancel(1002)
    }
}

class MapsBridgeService : NotificationListenerService() {

    private var lastInstructionKey = ""
    private var lastBucket = Int.MAX_VALUE
    private var lastEmitAt = 0L

    private val distanceRegex = Regex(
        """(\d+(?:[.,]\d+)?)\s*(km|meter|m)\b""",
        RegexOption.IGNORE_CASE
    )

    override fun onListenerConnected() {
        super.onListenerConnected()
        MapsBridgeHelper.ensureChannel(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName != MapsBridgeHelper.MAPS_PACKAGE) return

        val notification = sbn.notification ?: return
        // Abaikan notifikasi summary grup
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        // Navigasi Google Maps selalu berstatus ongoing.
        // Filter ini membuang notifikasi promo/ulasan tempat.
        if (!sbn.isOngoing) return

        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val titleBig = extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()

        // Simpan raw log untuk memudahkan pengecekan format Google Maps di HP kamu
        MapsBridgeHelper.lastRawLog = buildString {
            appendLine("title: $title")
            if (titleBig.isNotEmpty()) appendLine("titleBig: $titleBig")
            appendLine("text: $text")
            if (bigText.isNotEmpty()) appendLine("bigText: $bigText")
            if (subText.isNotEmpty()) appendLine("subText: $subText")
        }.trim()

        val primaryTitle = titleBig.ifEmpty { title }
        val primaryText = bigText.ifEmpty { text }
        if (primaryTitle.isEmpty() && primaryText.isEmpty()) return

        // Ekstrak jarak belokan hanya dari title/text (bukan subText yang berisi jarak total)
        val distMatchTitle = distanceRegex.find(primaryTitle)
        val distMatchText = if (distMatchTitle == null) distanceRegex.find(primaryText) else null
        val distMatch = distMatchTitle ?: distMatchText
        val distanceMeters = distMatch?.let { parseMeters(it) }

        val rawCombined = listOf(primaryTitle, primaryText)
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(" ")

        // Bersihkan angka jarak dari kalimat instruksi agar tidak dobel
        val cleanedInstruction = rawCombined
            .replace(distanceRegex, "")
            .replace(Regex("""[·•\-–]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

        val dirTag = extractDirection(cleanedInstruction)
        val shortStreet = cleanedInstruction.take(55).ifEmpty { "Ikuti rute" }
        val instructionKey = cleanedInstruction.lowercase().ifEmpty { dirTag }

        val now = System.currentTimeMillis()
        val currentBucket = bucketFor(distanceMeters)
        val isNewInstruction = instructionKey != lastInstructionKey
        val isMilestoneDrop = distanceMeters != null && currentBucket < lastBucket

        val shouldEmit = when {
            isNewInstruction && (now - lastEmitAt >= 1500L) -> true
            !isNewInstruction && isMilestoneDrop && (now - lastEmitAt >= 4000L) -> true
            else -> false
        }

        if (!shouldEmit) return

        val distLabel = formatDistance(distanceMeters)
        val bandTitle = when {
            distLabel.isNotEmpty() && dirTag.isNotEmpty() -> "$distLabel  $dirTag"
            distLabel.isNotEmpty() -> distLabel
            dirTag.isNotEmpty() -> dirTag
            else -> "NAV"
        }

        val bandBody = if (subText.isNotEmpty()) {
            val etaSnippet = subText.take(24)
            "$shortStreet\n$etaSnippet"
        } else {
            shortStreet
        }

        MapsBridgeHelper.sendToBand(this, bandTitle, bandBody)

        lastInstructionKey = instructionKey
        // Hanya turunkan bucket jika instruksi baru atau benar-benar makin dekat (anti GPS loncat balik)
        lastBucket = if (isNewInstruction) currentBucket else minOf(lastBucket, currentBucket)
        lastEmitAt = now
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName != MapsBridgeHelper.MAPS_PACKAGE) return
        if (sbn.isOngoing) {
            lastInstructionKey = ""
            lastBucket = Int.MAX_VALUE
            MapsBridgeHelper.clearActive(this)
        }
    }

    private fun parseMeters(match: MatchResult): Int? {
        val numberStr = match.groupValues[1].replace(",", ".")
        val unit = match.groupValues[2].lowercase()
        val value = numberStr.toDoubleOrNull() ?: return null
        return if (unit == "km") (value * 1000.0).roundToInt() else value.roundToInt()
    }

    private fun formatDistance(meters: Int?): String {
        if (meters == null) return ""
        return if (meters >= 1000) {
            val km = meters / 1000.0
            String.format("%.1f km", km).replace(".", ",")
        } else {
            "$meters m"
        }
    }

    private fun bucketFor(meters: Int?): Int {
        if (meters == null) return Int.MAX_VALUE
        return when {
            meters <= 50 -> 50
            meters <= 100 -> 100
            meters <= 200 -> 200
            meters <= 500 -> 500
            meters <= 1000 -> 1000
            else -> Int.MAX_VALUE
        }
    }

    private fun extractDirection(text: String): String {
        val lower = text.lowercase()
        return when {
            lower.contains("tiba") || lower.contains("arrived") || lower.contains("sampai") -> "SAMPAI"
            lower.contains("putar balik") || lower.contains("balik arah") || lower.contains("u-turn") -> "U-TURN"
            lower.contains("bundaran") || lower.contains("roundabout") -> "BUNDARAN"
            lower.contains("serong kiri") || lower.contains("ambil jalur kiri") ||
                lower.contains("tetap di kiri") || lower.contains("slight left") ||
                lower.contains("keep left") -> "\\ KIRI"
            lower.contains("serong kanan") || lower.contains("ambil jalur kanan") ||
                lower.contains("tetap di kanan") || lower.contains("slight right") ||
                lower.contains("keep right") -> "/ KANAN"
            lower.contains("kiri") || lower.contains("left") -> "<< KIRI"
            lower.contains("kanan") || lower.contains("right") -> ">> KANAN"
            lower.contains("lurus") || lower.contains("terus") ||
                lower.contains("straight") || lower.contains("continue") -> "^^ LURUS"
            else -> "NAV"
        }
    }
}


package com.seatwatch

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.app.Notification
import androidx.work.Worker
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale

class CheckWorker(private val ctx: Context, p: WorkerParameters) : Worker(ctx, p) {
    private val sp = ctx.getSharedPreferences("sw", Context.MODE_PRIVATE)
    private fun g(k: String) = sp.getString(k, "")!!.trim()
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun say(s: String) {
        val t = SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date())
        sp.edit().putString("last", "$s\n(checked $t)").apply()
    }

    private fun notify(title: String, text: String) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("seat", "Seat alerts", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, "seat").setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(pi).setAutoCancel(true).build()
        nm.notify((System.currentTimeMillis() % 100000).toInt(), n)
    }

    private fun stopWatching() { WorkManager.getInstance(ctx).cancelUniqueWork("watch") }

    override fun doWork(): Result {
        try { if (LocalDate.now().isAfter(LocalDate.parse(g("date")))) { say("Journey date passed. Stopped."); stopWatching(); return Result.success() } }
        catch (e: Exception) { say("Date must look like 2026-12-10."); return Result.success() }

        val url = "https://ir.railcore.tech/v1/availability/seats?train_number=${enc(g("train").uppercase())}" +
            "&from=${enc(g("from").uppercase())}&to=${enc(g("to").uppercase())}&date=${enc(g("date"))}" +
            "&class=${enc(g("cls").uppercase())}&quota=${enc(g("quota").ifEmpty { "GN" }.uppercase())}"
        val code: Int
        val body: String
        try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.setRequestProperty("X-RailCore-Key", g("key"))
            c.setRequestProperty("Accept", "application/json")
            c.connectTimeout = 20000; c.readTimeout = 25000
            code = c.responseCode
            body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
        } catch (e: Exception) { say("Network problem, will retry."); return Result.success() }

        if (code !in 200..299) {
            val err = try { JSONObject(body).getJSONObject("error") } catch (e: Exception) { null }
            val msg = err?.optString("message") ?: "HTTP $code"
            if (code == 429 || code >= 500) { say("Temporary error ($code), will retry."); return Result.success() }
            say("Stopped: $msg"); notify("Seat Watch stopped", msg); stopWatching(); return Result.success()
        }

        val classes = JSONObject(body).getJSONObject("data").getJSONArray("classes")
        var c: JSONObject? = null
        for (i in 0 until classes.length()) {
            val x = classes.getJSONObject(i)
            if (x.optString("class_code") == g("cls").uppercase()) c = x
        }
        if (c == null && classes.length() > 0) c = classes.getJSONObject(0)
        if (c == null) { say("No data for that class."); return Result.success() }

        val st = c.optString("status")
        val text = c.optString("availability_text", st)
        val wl = if (c.isNull("waitlist_count")) Int.MAX_VALUE else c.optInt("waitlist_count")
        val goal = sp.getInt("goal", 0)
        val meets = when {
            st == "AVAILABLE" -> true
            goal == 0 -> false
            st == "RAC" -> true
            goal == 1 -> false
            else -> st == "WAITLIST" && wl <= (g("wlmax").toIntOrNull() ?: 10)
        }
        say("${g("train")} ${g("cls")}: $text")
        if (meets && !sp.getBoolean("prevMeets", false)) {
            notify("Seat alert: ${g("train")} ${g("cls")} ${g("date")}", "$text. Your target is met, book now.")
            stopWatching()
            say("$text\nTarget met. Watching stopped.")
        }
        sp.edit().putBoolean("prevMeets", meets).apply()
        return Result.success()
    }
}

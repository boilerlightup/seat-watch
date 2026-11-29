package com.seatwatch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate

class CheckWorker(private val ctx: Context, p: WorkerParameters) : Worker(ctx, p) {

    override fun doWork(): Result {
        val only = inputData.getString("id")
        val list = Store.load(ctx).filter { only == null || it.id == only }
        val key = Store.key(ctx)
        if (key.isBlank()) {
            list.forEach { j -> Store.update(ctx, j.id) { it.busyAt = 0L; it.err = "Add your API key on the home screen." } }
            return Result.success()
        }
        var first = true
        for (j in list) {
            try {
                if (LocalDate.now().isAfter(LocalDate.parse(j.date))) { Store.remove(ctx, j.id); continue }
            } catch (e: Exception) { }
            if (!first) Thread.sleep(1500)
            first = false
            checkOne(j, key)
        }
        return Result.success()
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun call(j: Journey, key: String): Triple<Int, String, Int> {
        val url = "https://ir.railcore.tech/v1/availability/seats?train_number=${enc(j.no)}" +
            "&from=${enc(j.from)}&to=${enc(j.to)}&date=${enc(j.date)}&class=${enc(j.cls)}&quota=${enc(j.quota)}"
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("X-RailCore-Key", key)
        c.setRequestProperty("Accept", "application/json")
        c.setRequestProperty("User-Agent", "seat-watch-android/2.0")
        c.connectTimeout = 20000
        c.readTimeout = 25000
        val code = c.responseCode
        val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
        val ra = c.getHeaderField("Retry-After")?.toIntOrNull() ?: 0
        return Triple(code, body, ra)
    }

    private fun fail(j: Journey, msg: String) {
        Store.update(ctx, j.id) { it.busyAt = 0L; it.err = msg }
    }

    private fun statusOf(c: JSONObject): Triple<String, Int, String> {
        val st = c.optString("status")
        val txt = c.optString("availability_text")
        fun num(k: String): Int {
            if (!c.isNull(k) && c.has(k)) { val v = c.optInt(k, -1); if (v >= 0) return v }
            val m = Regex("(\\d+)").findAll(txt).lastOrNull()
            return m?.value?.toIntOrNull() ?: 9999
        }
        return when (st) {
            "AVAILABLE" -> { val n = num("available_count"); Triple("avail", n, "AVL $n") }
            "RAC" -> { val n = num("rac_count"); Triple("rac", n, "RAC $n") }
            "WAITLIST" -> { val n = num("waitlist_count"); Triple("wl", n, "WL $n") }
            "REGRET", "NOT_AVAILABLE" -> Triple("regret", 0, "Regret")
            "TRAIN_CANCELLED" -> Triple("other", 0, "Cancelled")
            "TRAIN_DEPARTED" -> Triple("other", 0, "Departed")
            else -> Triple("other", 0, if (txt.isBlank()) "Unknown" else txt)
        }
    }

    private fun checkOne(j: Journey, key: String) {
        var r = try { call(j, key) } catch (e: Exception) { fail(j, "Network problem, will retry."); return }
        if (r.first == 429) {
            Thread.sleep(r.third.coerceIn(5, 60) * 1000L)
            r = try { call(j, key) } catch (e: Exception) { fail(j, "Network problem, will retry."); return }
        }
        if (r.first !in 200..299) {
            val raw = try { JSONObject(r.second).getJSONObject("error").optString("message") } catch (e: Exception) { "" }
            val msg = if (raw.isBlank()) "Error ${r.first}" else raw
            val previous = j.err
            fail(j, msg)
            if (r.first in listOf(401, 402, 403) && previous != msg) alert("Seat Watch problem", msg)
            return
        }
        val classes = try { JSONObject(r.second).getJSONObject("data").getJSONArray("classes") } catch (e: Exception) { null }
        if (classes == null) { fail(j, "Unexpected reply from RailCore."); return }
        var found: JSONObject? = null
        for (i in 0 until classes.length()) {
            val x = classes.getJSONObject(i)
            if (x.optString("class_code") == j.cls) found = x
        }
        val cc = found
        if (cc == null) { fail(j, "No data for class ${j.cls}."); return }
        val (type, n, label) = statusOf(cc)
        val hitNow = type != "other" && meetsRule(j.ctype, j.cn, j.cmode, type, n)
        var was = false
        Store.update(ctx, j.id) {
            was = it.hit
            it.stype = type; it.sn = n; it.slabel = label
            it.at = System.currentTimeMillis(); it.hit = hitNow; it.busyAt = 0L; it.err = ""
        }
        if (hitNow && !was) {
            alert("Seat alert: ${j.no} ${j.cls} on ${j.date}", "Status is $label. Your target is met, book now.")
        }
    }

    private fun alert(title: String, text: String) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("seat", "Seat alerts", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, "seat")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(pi).setAutoCancel(true).build()
        nm.notify((System.nanoTime() % 100000).toInt(), n)
    }
}

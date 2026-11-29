package com.seatwatch

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.*
import androidx.work.*
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {
    private val fields = LinkedHashMap<String, EditText>()
    private lateinit var goal: Spinner
    private lateinit var status: TextView
    private val prefs by lazy { getSharedPreferences("sw", Context.MODE_PRIVATE) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(28), dp(16), dp(24))
        }
        root.addView(TextView(this).apply { text = "Seat Watch"; textSize = 26f })
        root.addView(TextView(this).apply {
            text = "Checks seat availability in the background and notifies you when your target is met. " +
                "Free RailCore plan: 500 requests a month, so a longer interval lasts longer."
            setPadding(0, dp(4), 0, dp(12))
        })
        fun add(key: String, hint: String, def: String = "") {
            val e = EditText(this).apply { this.hint = hint; setText(prefs.getString(key, def)); setSingleLine() }
            fields[key] = e; root.addView(e)
        }
        add("key", "RailCore API key")
        add("train", "Train number (e.g. 12301)")
        add("from", "From station code (e.g. PRYJ)")
        add("to", "To station code (e.g. NDLS)")
        add("date", "Journey date YYYY-MM-DD")
        add("cls", "Class (SL, 3A, 2A, CC...)", "3A")
        add("quota", "Quota (GN, TQ, SS, LD)", "GN")
        goal = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Alert: confirmed seat", "Alert: RAC or better", "Alert: waitlist at or below..."))
            setSelection(prefs.getInt("goal", 0))
        }
        root.addView(goal)
        add("wlmax", "Waitlist number (for the waitlist option)", "10")
        add("interval", "Minutes between checks (minimum 15)", "60")

        fun btn(t: String, f: () -> Unit) = Button(this).apply { text = t; setOnClickListener { f() } }
        root.addView(btn("Start watching") { start() })
        root.addView(btn("Check now") { save(); checkNow() })
        root.addView(btn("Stop") {
            WorkManager.getInstance(this).cancelUniqueWork("watch")
            prefs.edit().putString("last", "Stopped.").apply(); refresh()
        })
        status = TextView(this).apply { setPadding(0, dp(12), 0, 0); textSize = 16f }
        root.addView(status)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() { super.onResume(); refresh() }
    private fun refresh() { status.text = prefs.getString("last", "Not started.") }

    private fun save() {
        val e = prefs.edit()
        fields.forEach { (k, v) -> e.putString(k, v.text.toString().trim()) }
        e.putInt("goal", goal.selectedItemPosition).putBoolean("prevMeets", false).apply()
    }

    private fun checkNow() {
        WorkManager.getInstance(this).enqueue(OneTimeWorkRequestBuilder<CheckWorker>()
            .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED)).build())
        prefs.edit().putString("last", "Checking...").apply(); refresh()
    }

    private fun start() {
        save()
        val need = listOf("key", "train", "from", "to", "date", "cls")
        if (need.any { fields[it]!!.text.isBlank() }) {
            Toast.makeText(this, "Fill in key, train, stations, date and class.", Toast.LENGTH_LONG).show(); return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        val mins = (fields["interval"]!!.text.toString().toLongOrNull() ?: 60L).coerceAtLeast(15L)
        val req = PeriodicWorkRequestBuilder<CheckWorker>(mins, TimeUnit.MINUTES)
            .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED)).build()
        WorkManager.getInstance(this)
            .enqueueUniquePeriodicWork("watch", ExistingPeriodicWorkPolicy.UPDATE, req)
        checkNow()
        Toast.makeText(this, "Watching every $mins min.", Toast.LENGTH_SHORT).show()
    }
}

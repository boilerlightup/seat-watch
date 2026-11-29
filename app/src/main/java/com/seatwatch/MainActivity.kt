package com.seatwatch

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private val handler = Handler(Looper.getMainLooper())
    private var listBox: LinearLayout? = null
    private var budget: TextView? = null
    private var lastSig = ""
    private var onHome = true

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        root = FrameLayout(this)
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        showHome()
    }

    override fun onResume() { super.onResume(); if (listBox != null) { fill(); tick() } }
    override fun onPause() { super.onPause(); handler.removeCallbacksAndMessages(null) }

    @Suppress("DEPRECATION")
    override fun onBackPressed() { if (!onHome) showHome() else super.onBackPressed() }

    /* ---------- small UI helpers ---------- */
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun box(fill: String, stroke: String? = null, strokeW: Int = 1, r: Int = 12): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(Color.parseColor(fill))
        g.cornerRadius = dp(r).toFloat()
        if (stroke != null) g.setStroke(dp(strokeW), Color.parseColor(stroke))
        return g
    }

    private fun tv(t: String, size: Float = 15f, bold: Boolean = false, color: String = "#1C2A24"): TextView {
        val v = TextView(this)
        v.text = t; v.textSize = size; v.setTextColor(Color.parseColor(color))
        if (bold) v.setTypeface(null, Typeface.BOLD)
        return v
    }

    private fun lab(t: String): TextView {
        val v = tv(t, 12f, false, "#65726A")
        v.setPadding(0, dp(10), 0, 0)
        return v
    }

    private fun btn(t: String, primary: Boolean = true, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = t; b.isAllCaps = false
        b.setTextColor(Color.parseColor(if (primary) "#FFFFFF" else "#0F5C4D"))
        b.background = box(if (primary) "#0F5C4D" else "#FFFFFF", "#0F5C4D", 1, 10)
        b.setOnClickListener { onClick() }
        return b
    }

    private fun lp(top: Int = 0): LinearLayout.LayoutParams {
        val p = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        p.topMargin = dp(top)
        return p
    }

    private fun field(hint: String, type: Int = InputType.TYPE_CLASS_TEXT, max: Int = 0, caps: Boolean = false): EditText {
        val e = EditText(this)
        e.hint = hint
        e.inputType = type or (if (caps) InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS else 0)
        e.setSingleLine()
        if (max > 0) e.filters = arrayOf<InputFilter>(InputFilter.LengthFilter(max))
        return e
    }

    private fun spin(items: List<String>, sel: Int = 0, onPick: (Int) -> Unit = {}): Spinner {
        val s = Spinner(this)
        s.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)
        s.setSelection(sel)
        s.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { onPick(pos) }
            override fun onNothingSelected(p: AdapterView<*>?) { }
        }
        return s
    }

    private fun toast(t: String) { Toast.makeText(this, t, Toast.LENGTH_LONG).show() }

    private fun page(title: String?, back: Boolean, body: (LinearLayout) -> Unit) {
        handler.removeCallbacksAndMessages(null)
        listBox = null; budget = null; onHome = !back
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(16), dp(28), dp(16), dp(40))
        if (title != null) {
            val h = LinearLayout(this)
            h.gravity = Gravity.CENTER_VERTICAL
            if (back) h.addView(btn("Back", false) { showHome() })
            val t = tv(title, 22f, true)
            t.setPadding(dp(12), 0, 0, 0)
            h.addView(t)
            col.addView(h, lp())
        }
        body(col)
        val sv = ScrollView(this)
        sv.setBackgroundColor(Color.parseColor("#EEF1ED"))
        sv.addView(col)
        root.removeAllViews()
        root.addView(sv)
    }

    /* ---------- scheduling ---------- */
    private fun net() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    private fun schedule() {
        val wm = WorkManager.getInstance(this)
        if (Store.load(this).isEmpty()) { wm.cancelUniqueWork("watch"); return }
        val f = Store.freq(this).toLong()
        val req = PeriodicWorkRequestBuilder<CheckWorker>(f, TimeUnit.HOURS)
            .setInitialDelay(f, TimeUnit.HOURS).setConstraints(net()).build()
        wm.enqueueUniquePeriodicWork("watch", ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    private fun checkNow(id: String) {
        Store.update(this, id) { it.busyAt = System.currentTimeMillis() }
        val req = OneTimeWorkRequestBuilder<CheckWorker>()
            .setInputData(workDataOf("id" to id)).setConstraints(net()).build()
        WorkManager.getInstance(this).enqueueUniqueWork("check-$id", ExistingWorkPolicy.KEEP, req)
        if (listBox != null) fill()
    }

    private fun checkAll() {
        val l = Store.load(this)
        if (l.isEmpty()) { toast("Add a journey first."); return }
        val now = System.currentTimeMillis()
        l.forEach { j -> Store.update(this, j.id) { it.busyAt = now } }
        val req = OneTimeWorkRequestBuilder<CheckWorker>().setConstraints(net()).build()
        WorkManager.getInstance(this).enqueueUniqueWork("check-all", ExistingWorkPolicy.KEEP, req)
        fill()
    }

    /* ---------- home ---------- */
    private fun showHome() {
        page(null, false) { c ->
            c.addView(tv("Seat Watch", 30f, true), lp())
            c.addView(tv("Get notified when your train's seat status reaches your target.", 14f, false, "#65726A"), lp(4))
            val a = btn("Add journey") { showAdd() }
            a.textSize = 18f; a.setPadding(dp(16), dp(22), dp(16), dp(22))
            c.addView(a, lp(18))
            val n = Store.load(this).size
            val cur = btn("Current check  ($n)", false) { showCurrent() }
            cur.textSize = 18f; cur.setPadding(dp(16), dp(22), dp(16), dp(22))
            c.addView(cur, lp(12))

            val card = LinearLayout(this)
            card.orientation = LinearLayout.VERTICAL
            card.background = box("#FFFFFF", "#D8DED7")
            card.setPadding(dp(14), dp(12), dp(14), dp(14))
            card.addView(tv("RailCore API key", 15f, true))
            val kf = field("Paste your key once", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            card.addView(kf)
            val k0 = Store.key(this)
            val st = tv(if (k0.isBlank()) "No key saved yet" else "Key saved (ends " + k0.takeLast(4) + ")", 13f, false, "#65726A")
            card.addView(btn("Save key") {
                val k = kf.text.toString().trim()
                if (k.length < 8) st.text = "Key looks too short."
                else { Store.setKey(this, k); kf.setText(""); st.text = "Key saved (ends " + k.takeLast(4) + ")" }
            }, lp(6))
            card.addView(st, lp(6))
            c.addView(card, lp(18))
        }
    }

    /* ---------- add journey ---------- */
    private fun showAdd() {
        page("Add journey", true) { c ->
            val no = field("Train number (e.g. 12301)", InputType.TYPE_CLASS_NUMBER, 5)
            val from = field("From station code (e.g. PRYJ)", InputType.TYPE_CLASS_TEXT, 5, true)
            val to = field("To station code (e.g. NDLS)", InputType.TYPE_CLASS_TEXT, 5, true)
            val today = LocalDate.now()
            val dates = (0..60).map { today.plusDays(it.toLong()) }
            val fmt = DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Locale.ENGLISH)
            val dateSp = spin(dates.mapIndexed { i, d ->
                d.format(fmt) + (if (i == 0) " (today)" else if (i == 1) " (tomorrow)" else "")
            }, 7)
            val classes = listOf("SL", "3A", "2A", "1A", "3E", "CC", "EC", "2S")
            val clsSp = spin(classes, 1)
            val quotas = listOf("GN", "TQ", "SS", "LD")
            val qSp = spin(listOf("General (GN)", "Tatkal (TQ)", "Senior citizen (SS)", "Ladies (LD)"))

            val types = listOf("avail", "rac", "wl", "regret")
            val modes = listOf("same", "worse", "exact")
            var upd: () -> Unit = { }
            val typeSp = spin(listOf("AVL", "RAC", "WL", "Regret"), 0) { upd() }
            val numF = field("Number", InputType.TYPE_CLASS_NUMBER, 3)
            numF.setText("10")
            val modeSp = spin(listOf(
                "This number or worse, same status type",
                "This number or worse, all the way to Regret",
                "Exactly this status"), 0) { upd() }
            val lad = LinearLayout(this)
            val cells = listOf("AVL", "RAC", "WL", "Regret").map { t ->
                val v = tv(t, 13f, true); v.gravity = Gravity.CENTER; v.setPadding(0, dp(8), 0, dp(8)); v
            }
            cells.forEach { v ->
                val p = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                p.setMargins(dp(2), 0, dp(2), 0)
                lad.addView(v, p)
            }
            val rule = tv("", 14f)
            rule.setPadding(dp(12), dp(10), dp(12), dp(10))
            rule.background = box("#FFFFFF", "#D8DED7", 1, 8)

            upd = {
                val t = types[typeSp.selectedItemPosition]
                val n = (numF.text.toString().toIntOrNull() ?: 1).coerceAtLeast(1)
                val m = modes[modeSp.selectedItemPosition]
                numF.isEnabled = t != "regret"; modeSp.isEnabled = t != "regret"
                val ti = types.indexOf(t)
                cells.forEachIndexed { i, cell ->
                    val on = if (t == "regret") i == 3 else if (m == "worse") i >= ti else i == ti
                    cell.background = box(if (on) "#0F5C4D" else "#E6E6E6", null, 0, 6)
                    cell.setTextColor(Color.parseColor(if (on) "#FFFFFF" else "#555555"))
                }
                val extra = if (t == "regret") "" else if (t == "avail") " More seats than that won't alert you."
                else " A better status, such as a confirmed seat, won't alert you."
                rule.text = "You'll be notified when " + ruleText(t, n, m) + "." + extra
            }
            numF.addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { upd() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { }
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { }
            })

            c.addView(no, lp(8)); c.addView(from, lp()); c.addView(to, lp())
            c.addView(lab("Journey date")); c.addView(dateSp, lp())
            c.addView(lab("Class")); c.addView(clsSp, lp())
            c.addView(lab("Quota")); c.addView(qSp, lp())
            c.addView(tv("Alert me when", 15f, true), lp(18))
            c.addView(lab("Status")); c.addView(typeSp, lp())
            c.addView(numF, lp())
            c.addView(lab("Match")); c.addView(modeSp, lp())
            c.addView(lad, lp(8))
            c.addView(rule, lp(8))
            c.addView(btn("Save journey") {
                val tn = no.text.toString().trim()
                val f = from.text.toString().trim().uppercase()
                val t2 = to.text.toString().trim().uppercase()
                if (tn.length != 5) { toast("Enter a 5-digit train number."); return@btn }
                if (f.isEmpty() || t2.isEmpty()) { toast("Enter both station codes."); return@btn }
                val j = Journey(
                    id = System.currentTimeMillis().toString(), no = tn, from = f, to = t2,
                    date = dates[dateSp.selectedItemPosition].toString(),
                    cls = classes[clsSp.selectedItemPosition], quota = quotas[qSp.selectedItemPosition],
                    ctype = types[typeSp.selectedItemPosition],
                    cn = (numF.text.toString().toIntOrNull() ?: 1).coerceAtLeast(1),
                    cmode = modes[modeSp.selectedItemPosition]
                )
                Store.add(this, j)
                schedule()
                checkNow(j.id)
                toast("Journey saved. Checking its status now.")
                showCurrent()
            }, lp(16))
            upd()
        }
    }

    /* ---------- current check ---------- */
    private fun showCurrent() {
        page("Current check", true) { c ->
            c.addView(lab("Check every"))
            val freqs = listOf(1, 6, 12, 24)
            val fs = spin(listOf("1 hour", "6 hours", "12 hours", "24 hours"),
                freqs.indexOf(Store.freq(this)).coerceAtLeast(0)) { pos ->
                val v = freqs[pos]
                if (v != Store.freq(this)) { Store.setFreq(this, v); schedule(); fill() }
            }
            c.addView(fs, lp())
            val bt = tv("", 12f, false, "#65726A")
            budget = bt
            c.addView(bt, lp(6))
            c.addView(btn("Check all now") { checkAll() }, lp(10))
            val lb = LinearLayout(this)
            lb.orientation = LinearLayout.VERTICAL
            listBox = lb
            c.addView(lb, lp(10))
            fill()
            tick()
        }
    }

    private fun tick() {
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({
            if (listBox != null) { if (Store.raw(this) != lastSig) fill(); tick() }
        }, 2500)
    }

    private fun fill() {
        val lb = listBox ?: return
        lastSig = Store.raw(this)
        val list = Store.load(this)
        val f = Store.freq(this)
        budget?.text = if (list.isEmpty()) "The frequency applies to every journey."
        else "${list.size} journey(s) x every $f h = about ${list.size * 30 * 24 / f} requests a month (free plan: 500)."
        lb.removeAllViews()
        if (list.isEmpty()) {
            lb.addView(tv("No journeys yet. Go back and tap Add journey.", 14f, false, "#65726A"))
            return
        }
        list.forEach { j -> lb.addView(card(j), lp(10)) }
    }

    private fun fd(d: String): String = try {
        LocalDate.parse(d).format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH))
    } catch (e: Exception) { d }

    private fun card(j: Journey): View {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.setPadding(dp(14), dp(12), dp(14), dp(12))
        c.background = if (j.hit) box("#FFFFFF", "#12805C", 2) else box("#FFFFFF", "#D8DED7", 1)
        val busy = System.currentTimeMillis() - j.busyAt < 180000L
        val (pillText, fg, bg) = when {
            busy -> Triple("Checking...", "#555555", "#E6E6E6")
            j.stype == "avail" -> Triple(j.slabel, "#12805C", "#DFF3EA")
            j.stype == "rac" -> Triple(j.slabel, "#9A6200", "#FBEFD2")
            j.stype == "wl" -> Triple(j.slabel, "#B3361F", "#FBE1DB")
            j.slabel.isBlank() -> Triple("Not checked", "#555555", "#E6E6E6")
            else -> Triple(j.slabel, "#555555", "#E6E6E6")
        }
        val top = LinearLayout(this)
        val left = LinearLayout(this)
        left.orientation = LinearLayout.VERTICAL
        left.addView(tv("${j.no} · ${j.from} to ${j.to}", 16f, true))
        left.addView(tv("${fd(j.date)}, ${j.cls}, ${j.quota}", 13f, false, "#65726A"))
        left.addView(tv("Alert: " + ruleText(j.ctype, j.cn, j.cmode), 13f, false, "#65726A"))
        val tf = SimpleDateFormat("d MMM, h:mm a", Locale.ENGLISH)
        val when2 = if (j.at > 0) "Checked " + tf.format(Date(j.at)) + ". Next about " +
            tf.format(Date(j.at + Store.freq(this) * 3600000L)) else "Waiting for first check"
        left.addView(tv(when2, 13f, false, "#65726A"))
        if (j.err.isNotBlank()) left.addView(tv(j.err, 13f, false, "#B3361F"))
        if (j.hit) left.addView(tv("Target met. Book now.", 13f, true, "#12805C"))
        top.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val pill = tv(pillText, 14f, true, fg)
        pill.background = box(bg, null, 0, 20)
        pill.setPadding(dp(12), dp(4), dp(12), dp(4))
        top.addView(pill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        c.addView(top)
        val row = LinearLayout(this)
        row.addView(btn("Check now") { checkNow(j.id) })
        row.addView(btn("Remove", false) { Store.remove(this, j.id); schedule(); fill() })
        c.addView(row, lp(8))
        return c
    }
}

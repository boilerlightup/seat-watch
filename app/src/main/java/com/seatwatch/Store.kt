package com.seatwatch

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class Journey(
    var id: String, var no: String, var from: String, var to: String, var date: String,
    var cls: String, var quota: String, var ctype: String, var cn: Int, var cmode: String,
    var stype: String = "", var sn: Int = 0, var slabel: String = "", var at: Long = 0L,
    var hit: Boolean = false, var busyAt: Long = 0L, var err: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("no", no); put("from", from); put("to", to); put("date", date)
        put("cls", cls); put("quota", quota); put("ctype", ctype); put("cn", cn); put("cmode", cmode)
        put("stype", stype); put("sn", sn); put("slabel", slabel); put("at", at)
        put("hit", hit); put("busyAt", busyAt); put("err", err)
    }

    companion object {
        fun from(o: JSONObject) = Journey(
            o.getString("id"), o.getString("no"), o.getString("from"), o.getString("to"), o.getString("date"),
            o.getString("cls"), o.getString("quota"), o.getString("ctype"), o.getInt("cn"), o.getString("cmode"),
            o.optString("stype"), o.optInt("sn"), o.optString("slabel"), o.optLong("at"),
            o.optBoolean("hit"), o.optLong("busyAt"), o.optString("err")
        )
    }
}

object Store {
    private fun sp(c: Context) = c.getSharedPreferences("sw2", Context.MODE_PRIVATE)

    @Synchronized fun raw(c: Context): String = sp(c).getString("list", "[]") ?: "[]"

    @Synchronized fun load(c: Context): MutableList<Journey> {
        val a = JSONArray(raw(c))
        val l = mutableListOf<Journey>()
        for (i in 0 until a.length()) l.add(Journey.from(a.getJSONObject(i)))
        return l
    }

    @Synchronized private fun write(c: Context, l: List<Journey>) {
        val a = JSONArray()
        l.forEach { a.put(it.toJson()) }
        sp(c).edit().putString("list", a.toString()).apply()
    }

    @Synchronized fun add(c: Context, j: Journey) { val l = load(c); l.add(0, j); write(c, l) }
    @Synchronized fun remove(c: Context, id: String) { val l = load(c); l.removeAll { it.id == id }; write(c, l) }
    @Synchronized fun update(c: Context, id: String, f: (Journey) -> Unit) {
        val l = load(c)
        val j = l.firstOrNull { it.id == id }
        if (j != null) { f(j); write(c, l) }
    }

    fun key(c: Context): String = (sp(c).getString("key", "") ?: "").trim()
    fun setKey(c: Context, k: String) { sp(c).edit().putString("key", k).apply() }
    fun freq(c: Context): Int = sp(c).getInt("freq", 1)
    fun setFreq(c: Context, f: Int) { sp(c).edit().putInt("freq", f).apply() }
}

/* Ticket ladder, best to worst: AVL max ... AVL 1, RAC 1 ... RAC max, WL 1 ... WL max, Regret */
fun scoreOf(t: String, n: Int): Int = when (t) {
    "avail" -> -n
    "rac" -> 1000 + n
    "wl" -> 2000 + n
    else -> 9000
}

fun meetsRule(ct: String, cn: Int, cm: String, t: String, n: Int): Boolean {
    if (ct == "regret") return t == "regret"
    if (cm == "exact") return t == ct && n == cn
    if (scoreOf(t, n) < scoreOf(ct, cn)) return false
    return cm == "worse" || t == ct
}

fun ruleText(ct: String, cn: Int, cm: String): String {
    val nm = when (ct) { "avail" -> "AVL"; "rac" -> "RAC"; "wl" -> "WL"; else -> "Regret" }
    if (ct == "regret") return "the status is Regret"
    if (cm == "exact") return "the status is exactly $nm $cn"
    if (cm == "worse") return "the status is $nm $cn or worse, all the way to Regret"
    if (ct == "avail") return "seats fall to AVL $cn or fewer (AVL $cn down to AVL 1)"
    return "the status is $nm $cn or longer ($nm $cn, $nm ${cn + 1}, $nm ${cn + 2} ...)"
}

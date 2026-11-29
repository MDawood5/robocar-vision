package com.example.robocarvision

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.webkit.WebView
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Single-screen dashboard for the RoboCar Vision server:
 * live annotated video, summary stats, recognised people, and objects seen.
 */
class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var web: WebView
    private lateinit var status: TextView
    private lateinit var peopleBox: LinearLayout
    private lateinit var objectsBox: LinearLayout
    private val statViews = LinkedHashMap<String, TextView>()
    private val thumbs = ConcurrentHashMap<String, Bitmap>()
    private var loadedServer = ""
    private var polling = false

    private var server: String
        get() = prefs.getString("server", "192.168.1.100:8000") ?: "192.168.1.100:8000"
        set(v) = prefs.edit().putString("server", v).apply()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("robocar", Context.MODE_PRIVATE)
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        polling = true
        loadStream()
        poll()
    }

    override fun onPause() {
        super.onPause()
        polling = false
        web.loadUrl("about:blank")
        loadedServer = ""
    }

    // ---------- UI ----------
    private fun text(s: String, size: Float = 14f, bold: Boolean = false, color: Int = Color.parseColor("#222222")) =
        TextView(this).apply {
            text = s
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(null, Typeface.BOLD)
        }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(24))
            setBackgroundColor(Color.parseColor("#F5F6F8"))
        }

        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(text("RoboCar Vision", 22f, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(Button(this).apply { text = "Server"; setOnClickListener { askServer() } })
        header.addView(Button(this).apply { text = "Reset"; setOnClickListener { confirmReset() } })
        root.addView(header)

        status = text("Connecting...", 12f, color = Color.GRAY)
        root.addView(status)

        web = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(240)).apply { topMargin = dp(8) }
        }
        root.addView(web)

        root.addView(sectionTitle("Summary"))
        val labels = listOf(
            "connected" to "Car stream", "fps" to "Processing FPS",
            "people_total" to "Unique people", "people_in_view" to "People in view now",
            "visits_total" to "Total visits", "objects_in_view" to "Objects in view now",
            "object_types" to "Object types seen", "places_visited" to "Distinct places (rough)",
            "area_m2" to "Area covered (m², needs telemetry)"
        )
        for ((key, label) in labels) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, dp(4)) }
            row.addView(text(label).apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) })
            val v = text("-", 14f, true)
            statViews[key] = v
            row.addView(v)
            root.addView(row)
        }

        root.addView(sectionTitle("People (tap to rename)"))
        peopleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(peopleBox)

        root.addView(sectionTitle("Objects seen in the room"))
        objectsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(objectsBox)

        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun sectionTitle(s: String) = text(s, 16f, true).apply { setPadding(0, dp(20), 0, dp(6)) }

    // ---------- networking ----------
    private fun http(method: String, path: String, body: String? = null): ByteArray {
        val c = URL("http://$server$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 3000
        c.readTimeout = 6000
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        return c.inputStream.use { it.readBytes() }
    }

    private fun loadStream() {
        if (loadedServer == server) return
        loadedServer = server
        val html = "<html><body style='margin:0;background:#000'>" +
            "<img src='http://$server/stream' style='width:100%;height:100%;object-fit:contain'/></body></html>"
        web.loadDataWithBaseURL("http://$server", html, "text/html", "utf-8", null)
    }

    private fun poll() {
        if (!polling) return
        Thread {
            try {
                val stats = JSONObject(String(http("GET", "/api/stats")))
                val people = JSONArray(String(http("GET", "/api/people")))
                val objs = JSONArray(String(http("GET", "/api/objects")))
                for (i in 0 until people.length()) {
                    val p = people.getJSONObject(i)
                    val key = "${p.getInt("id")}_${p.getInt("thumb_v")}"
                    if (!thumbs.containsKey(key)) {
                        val b = http("GET", "/api/people/${p.getInt("id")}/thumb")
                        BitmapFactory.decodeByteArray(b, 0, b.size)?.let { thumbs[key] = it }
                    }
                }
                runOnUiThread { render(stats, people, objs) }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Can't reach server at $server (${e.message})" }
            }
        }.start()
        ui.postDelayed({ poll() }, 2000)
    }

    // ---------- rendering ----------
    private fun render(stats: JSONObject, people: JSONArray, objs: JSONArray) {
        status.text = "Server: $server"
        statViews["connected"]?.text = if (stats.getBoolean("connected")) "online" else "car offline"
        for ((key, view) in statViews) {
            if (key != "connected" && stats.has(key)) view.text = stats.get(key).toString()
        }

        peopleBox.removeAllViews()
        if (people.length() == 0) peopleBox.addView(text("No faces seen yet", 13f, color = Color.GRAY))
        for (i in 0 until people.length()) {
            val p = people.getJSONObject(i)
            val id = p.getInt("id")
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
                setOnClickListener { askName(id, p.getString("name")) }
            }
            val img = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(64), dp(64))
                scaleType = ImageView.ScaleType.CENTER_CROP
                thumbs["${id}_${p.getInt("thumb_v")}"]?.let { setImageBitmap(it) }
            }
            row.addView(img)
            val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
            info.addView(text(p.getString("name"), 15f, true))
            val v = p.getInt("visits")
            info.addView(text("$v visit${if (v == 1) "" else "s"} · last seen ${ago(p.getDouble("last_seen"))}", 12f, color = Color.GRAY))
            row.addView(info)
            peopleBox.addView(row)
        }

        objectsBox.removeAllViews()
        if (objs.length() == 0) objectsBox.addView(text("Nothing detected yet", 13f, color = Color.GRAY))
        for (i in 0 until objs.length()) {
            val o = objs.getJSONObject(i)
            objectsBox.addView(text("${o.getString("name")}  ×${o.getInt("max_in_view")} (max at once)", 14f).apply {
                setPadding(0, dp(3), 0, dp(3))
            })
        }
    }

    private fun ago(epoch: Double): String {
        val s = (System.currentTimeMillis() / 1000.0 - epoch).toLong()
        return when {
            s < 10 -> "just now"
            s < 60 -> "${s}s ago"
            s < 3600 -> "${s / 60}m ago"
            s < 86400 -> "${s / 3600}h ago"
            else -> "${s / 86400}d ago"
        }
    }

    // ---------- dialogs ----------
    private fun askServer() {
        val input = EditText(this).apply { setText(server); hint = "192.168.1.100:8000" }
        AlertDialog.Builder(this)
            .setTitle("Server address (PC running the server)")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                server = input.text.toString().trim().removePrefix("http://").trimEnd('/')
                loadStream()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askName(id: Int, current: String) {
        val input = EditText(this).apply { setText(current) }
        AlertDialog.Builder(this)
            .setTitle("Name this person")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val body = JSONObject().put("name", input.text.toString()).toString()
                Thread { try { http("POST", "/api/people/$id/name", body) } catch (_: Exception) {} }.start()
            }
            .setNeutralButton("Forget this face") { _, _ ->
                Thread { try { http("DELETE", "/api/people/$id") } catch (_: Exception) {} }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setTitle("Erase everything?")
            .setMessage("Deletes all stored faces, visit counts, objects and coverage on the server.")
            .setPositiveButton("Erase") { _, _ ->
                Thread { try { http("POST", "/api/reset") } catch (_: Exception) {} }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}

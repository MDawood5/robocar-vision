package com.example.robocarvision

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.ArrayList
import java.util.Date
import java.util.HashMap
import java.util.HashSet
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * RoboCar Vision - dark dashboard for the PC vision server.
 * Live annotated video, summary cards, recognised people, objects, and a live activity feed.
 */
class MainActivity : Activity() {

    companion object {
        const val DEFAULT_SERVER = "192.168.1.21:8000"
        val BG = Color.parseColor("#090D16")
        val CARD = Color.parseColor("#131A2A")
        val CARD2 = Color.parseColor("#1B2438")
        val LINE = Color.parseColor("#232C42")
        val PURPLE = Color.parseColor("#A78BFA")
        val CYAN = Color.parseColor("#22D3EE")
        val PINK = Color.parseColor("#F472B6")
        val ACCENT = Color.parseColor("#4F8CFF")
        val GREEN = Color.parseColor("#2ECC71")
        val RED = Color.parseColor("#FF5A5F")
        val AMBER = Color.parseColor("#FFB84D")
        val TEXT = Color.parseColor("#E8ECF4")
        val MUTED = Color.parseColor("#8A93A6")
    }

    private lateinit var prefs: SharedPreferences
    private val ui = Handler(Looper.getMainLooper())

    private lateinit var web: WebView
    private lateinit var videoBox: FrameLayout
    private lateinit var liveBadge: TextView
    private lateinit var fpsBadge: TextView
    private lateinit var banner: TextView
    private lateinit var subtitle: TextView
    private lateinit var peopleBox: LinearLayout
    private lateinit var objectsBox: LinearLayout
    private lateinit var feedBox: LinearLayout

    private val statViews = HashMap<String, TextView>()
    private val thumbs = ConcurrentHashMap<String, Bitmap>()
    private val events = ArrayList<Pair<String, String>>()

    private var loadedServer = ""
    private var polling = false
    private var videoBig = false

    private var firstLoad = true
    private var prevVisits: Map<Int, Int> = HashMap()
    private var prevObjects: Set<String> = HashSet()
    private var prevOnline = false

    private var server: String
        get() = prefs.getString("server", DEFAULT_SERVER) ?: DEFAULT_SERVER
        set(v) = prefs.edit().putString("server", v).apply()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("robocar", Context.MODE_PRIVATE)
        window.statusBarColor = BG
        window.navigationBarColor = BG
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

    // ---------------------------------------------------------------- helpers
    private fun rounded(color: Int, radius: Int, stroke: Int = 0): GradientDrawable {
        val d = GradientDrawable()
        d.setColor(color)
        d.cornerRadius = dp(radius).toFloat()
        if (stroke != 0) d.setStroke(dp(1), stroke)
        return d
    }

    private fun circle(color: Int): GradientDrawable {
        val d = GradientDrawable()
        d.shape = GradientDrawable.OVAL
        d.setColor(color)
        return d
    }

    private fun label(s: String, size: Float = 14f, color: Int = TEXT, bold: Boolean = false): TextView {
        val t = TextView(this)
        t.text = s
        t.textSize = size
        t.setTextColor(color)
        if (bold) t.setTypeface(null, Typeface.BOLD)
        return t
    }

    private fun card(): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.background = rounded(CARD, 18, LINE)
        c.setPadding(dp(16), dp(14), dp(16), dp(14))
        return c
    }

    private fun params(w: Int, h: Int, top: Int = 0, weight: Float = 0f): LinearLayout.LayoutParams {
        val p = LinearLayout.LayoutParams(w, h, weight)
        p.topMargin = dp(top)
        return p
    }

    private fun sectionTitle(s: String): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(2), dp(24), 0, dp(10))
        val bar = View(this)
        bar.background = rounded(ACCENT, 2)
        row.addView(bar, LinearLayout.LayoutParams(dp(4), dp(16)))
        val t = label(s, 13f, TEXT, true)
        t.letterSpacing = 0.1f
        t.setPadding(dp(10), 0, 0, 0)
        row.addView(t)
        return row
    }

    private fun pill(text: String, color: Int): TextView {
        val t = label(text, 11f, Color.WHITE, true)
        t.background = rounded(color, 20)
        t.setPadding(dp(10), dp(4), dp(10), dp(4))
        return t
    }

    // ---------------------------------------------------------------- UI
    private fun buildUi() {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(20), dp(16), dp(32))
        root.setBackgroundColor(BG)

        // hero header
        val hero = LinearLayout(this)
        hero.orientation = LinearLayout.HORIZONTAL
        hero.gravity = Gravity.CENTER_VERTICAL
        val heroBg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor("#1D3FA8"), Color.parseColor("#6D28D9"))
        )
        heroBg.cornerRadius = dp(22).toFloat()
        hero.background = heroBg
        hero.setPadding(dp(16), dp(16), dp(14), dp(16))
        val logo = label("\uD83E\uDD16", 26f)
        logo.gravity = Gravity.CENTER
        logo.background = circle(Color.parseColor("#33FFFFFF"))
        hero.addView(logo, LinearLayout.LayoutParams(dp(50), dp(50)))
        val titles = LinearLayout(this)
        titles.orientation = LinearLayout.VERTICAL
        titles.setPadding(dp(14), 0, 0, 0)
        titles.addView(label("Dodge Bot", 23f, Color.WHITE, true))
        subtitle = label("Connecting...", 12f, Color.parseColor("#CFE0FF"))
        titles.addView(subtitle)
        hero.addView(titles, params(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f))
        val gear = label("\u2699", 20f, Color.WHITE)
        gear.gravity = Gravity.CENTER
        gear.background = circle(Color.parseColor("#33FFFFFF"))
        gear.setOnClickListener { showMenu() }
        hero.addView(gear, LinearLayout.LayoutParams(dp(42), dp(42)))
        root.addView(hero)

        // alert banner
        banner = label("", 14f, Color.WHITE, true)
        banner.background = rounded(ACCENT, 14)
        banner.setPadding(dp(16), dp(12), dp(16), dp(12))
        banner.visibility = View.GONE
        root.addView(banner, params(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 12))

        // video
        videoBox = FrameLayout(this)
        videoBox.background = rounded(Color.BLACK, 18, LINE)
        videoBox.outlineProvider = ViewOutlineProvider.BACKGROUND
        videoBox.clipToOutline = true
        web = WebView(this)
        web.setBackgroundColor(Color.BLACK)
        videoBox.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val tap = View(this)
        tap.setOnClickListener { toggleVideoSize() }
        videoBox.addView(tap, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        liveBadge = pill("● CONNECTING", AMBER)
        val lp1 = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START)
        lp1.setMargins(dp(12), dp(12), 0, 0)
        videoBox.addView(liveBadge, lp1)
        fpsBadge = pill("- FPS", Color.parseColor("#99000000"))
        val lp2 = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
        lp2.setMargins(0, dp(12), dp(12), 0)
        videoBox.addView(fpsBadge, lp2)
        root.addView(videoBox, params(ViewGroup.LayoutParams.MATCH_PARENT, dp(230), 14))
        root.addView(label("Tap the video to make it bigger", 11f, MUTED).apply { gravity = Gravity.CENTER },
            params(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 6))

        // car controls
        root.addView(sectionTitle("DRIVE"))
        root.addView(buildControls())

        // summary cards
        root.addView(sectionTitle("OVERVIEW"))
        root.addView(statRow(
            statCard("people_total", "👤", "Unique people", ACCENT),
            statCard("visits_total", "🔁", "Total visits", PURPLE)))
        root.addView(statRow(
            statCard("objects_in_view", "👁", "Objects in view", GREEN),
            statCard("object_types", "📦", "Object types seen", AMBER)))
        root.addView(statRow(
            statCard("places_visited", "🗺", "Places explored", CYAN),
            statCard("uptime", "⏱", "Running for", PINK)))

        // people
        root.addView(sectionTitle("PEOPLE"))
        peopleBox = LinearLayout(this)
        peopleBox.orientation = LinearLayout.VERTICAL
        root.addView(peopleBox)

        // objects
        root.addView(sectionTitle("WHAT'S IN THE ROOM"))
        objectsBox = LinearLayout(this)
        objectsBox.orientation = LinearLayout.VERTICAL
        val objCard = card()
        objCard.addView(objectsBox)
        root.addView(objCard)

        // activity
        root.addView(sectionTitle("LIVE ACTIVITY"))
        feedBox = LinearLayout(this)
        feedBox.orientation = LinearLayout.VERTICAL
        val feedCard = card()
        feedCard.addView(feedBox)
        root.addView(feedCard)
        renderFeed()

        val footer = label("Dodge Bot \u00B7 autonomous vision car", 11f, MUTED)
        footer.gravity = Gravity.CENTER
        root.addView(footer, params(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 28))

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(BG)
        scroll.addView(root)
        setContentView(scroll)
    }

    // ---------------------------------------------------------------- car controls
    private fun sendCar(cmd: String) {
        val path = "/api/car?cmd=$cmd"
        Thread { try { http("GET", path) } catch (e: Exception) { } }.start()
    }

    private fun ctrlButton(text: String, color: Int, cmd: String, hold: Boolean): TextView {
        val b = label(text, 15f, Color.WHITE, true)
        b.gravity = Gravity.CENTER
        b.background = rounded(color, 14)
        var repeater: Runnable? = null
        b.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent.requestDisallowInterceptTouchEvent(true)
                    v.alpha = 0.6f
                    sendCar(cmd)
                    if (hold) {
                        val r = object : Runnable {
                            override fun run() { sendCar(cmd); ui.postDelayed(this, 300) }
                        }
                        repeater = r
                        ui.postDelayed(r, 300)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.alpha = 1f
                    repeater?.let { ui.removeCallbacks(it) }
                    repeater = null
                    if (hold) sendCar("S")
                }
            }
            true
        }
        return b
    }

    private fun buildControls(): LinearLayout {
        val c = card()
        fun row(vararg v: View?): LinearLayout {
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            for (x in v) {
                val w = x ?: View(this)
                r.addView(w, LinearLayout.LayoutParams(0, dp(56), 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            }
            return r
        }
        c.addView(row(null, ctrlButton("▲ FORWARD", ACCENT, "F", true), null))
        c.addView(row(ctrlButton("◀ LEFT", ACCENT, "A", true), ctrlButton("■ STOP", RED, "S", false), ctrlButton("RIGHT ▶", ACCENT, "D", true)))
        c.addView(row(null, ctrlButton("▼ BACK", ACCENT, "B", true), null))
        val pat = ctrlButton("▶ PATROL  (auto square loop)", AMBER, "P", false)
        pat.setTextColor(Color.BLACK)
        c.addView(pat, params(ViewGroup.LayoutParams.MATCH_PARENT, dp(56), 8))
        c.addView(label("SERVO  (camera / arm)", 12f, MUTED, true),
            params(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 14))
        val angText = label("90°", 16f, TEXT, true)
        val bar = SeekBar(this)
        bar.max = 180
        bar.progress = 90
        var lastSentAngle = -1
        var lastSentAt = 0L
        fun sendAngle(a: Int, force: Boolean) {
            val now = System.currentTimeMillis()
            if (a == lastSentAngle || (!force && now - lastSentAt < 80)) return
            lastSentAngle = a
            lastSentAt = now
            Thread { try { http("GET", "/api/car?angle=$a") } catch (e: Exception) { } }.start()
        }
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                angText.text = "$p°"
                if (fromUser) sendAngle(p, false)
            }
            override fun onStartTrackingTouch(sb: SeekBar) {
                sb.parent.requestDisallowInterceptTouchEvent(true)
            }
            override fun onStopTrackingTouch(sb: SeekBar) { sendAngle(sb.progress, true) }
        })
        val sRow = LinearLayout(this)
        sRow.orientation = LinearLayout.HORIZONTAL
        sRow.gravity = Gravity.CENTER_VERTICAL
        sRow.addView(bar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sRow.addView(angText, LinearLayout.LayoutParams(dp(52), ViewGroup.LayoutParams.WRAP_CONTENT))
        c.addView(sRow, params(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 4))
        val centerBtn = label("CENTER SERVO", 13f, Color.WHITE, true)
        centerBtn.gravity = Gravity.CENTER
        centerBtn.background = rounded(PURPLE, 14)
        centerBtn.setOnClickListener { bar.progress = 90; sendAngle(90, true) }
        c.addView(centerBtn, params(ViewGroup.LayoutParams.MATCH_PARENT, dp(44), 8))
        c.addView(label("Hold a button to move. STOP or any button ends patrol.", 11f, MUTED).apply { gravity = Gravity.CENTER },
            params(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 8))
        return c
    }

    private fun statRow(a: View, b: View): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        val pa = params(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f)
        pa.marginEnd = dp(5)
        val pb = params(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f)
        pb.marginStart = dp(5)
        row.addView(a, pa)
        row.addView(b, pb)
        val rp = params(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 10)
        row.layoutParams = rp
        return row
    }

    private fun statCard(key: String, icon: String, name: String, tint: Int): LinearLayout {
        val c = card()
        val badge = label(icon, 16f)
        badge.gravity = Gravity.CENTER
        badge.background = circle((tint and 0x00FFFFFF) or 0x33000000)
        c.addView(badge, LinearLayout.LayoutParams(dp(36), dp(36)))
        val v = label("-", 28f, TEXT, true)
        statViews[key] = v
        c.addView(v, params(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 8))
        c.addView(label(name, 12f, MUTED))
        return c
    }

    private fun toggleVideoSize() {
        videoBig = !videoBig
        val p = videoBox.layoutParams
        p.height = if (videoBig) dp(380) else dp(230)
        videoBox.layoutParams = p
    }

    private fun setStatus(online: Boolean, serverReachable: Boolean) {
        val text: String
        val color: Int
        if (!serverReachable) {
            text = "● SERVER OFFLINE"; color = RED
            subtitle.text = "Can't reach $server"
        } else if (online) {
            text = "● LIVE"; color = GREEN
            subtitle.text = "Connected to $server"
        } else {
            text = "● CAR OFFLINE"; color = AMBER
            subtitle.text = "Server OK, waiting for the car's video"
        }
        liveBadge.text = text
        liveBadge.background = rounded(color, 20)
    }

    // ---------------------------------------------------------------- networking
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
                        try {
                            val b = http("GET", "/api/people/${p.getInt("id")}/thumb")
                            val bmp = BitmapFactory.decodeByteArray(b, 0, b.size)
                            if (bmp != null) thumbs[key] = bmp
                        } catch (e: Exception) {
                            // no thumbnail yet
                        }
                    }
                }
                runOnUiThread { render(stats, people, objs) }
            } catch (e: Exception) {
                runOnUiThread { setStatus(false, false) }
            }
        }.start()
        ui.postDelayed({ poll() }, 2000)
    }

    // ---------------------------------------------------------------- rendering
    private fun uptimeText(sec: Long): String {
        val h = sec / 3600
        val m = (sec % 3600) / 60
        return if (h > 0) "${h}h ${m}m" else "${m}m ${sec % 60}s"
    }

    private fun render(stats: JSONObject, people: JSONArray, objs: JSONArray) {
        val online = stats.optBoolean("connected", false)
        setStatus(online, true)
        fpsBadge.text = String.format(Locale.US, "%.1f FPS", stats.optDouble("fps", 0.0))

        statViews["people_total"]?.text = stats.optInt("people_total").toString()
        statViews["visits_total"]?.text = stats.optInt("visits_total").toString()
        statViews["objects_in_view"]?.text = stats.optInt("objects_in_view").toString()
        statViews["object_types"]?.text = stats.optInt("object_types").toString()
        statViews["places_visited"]?.text = stats.optInt("places_visited").toString()
        statViews["uptime"]?.text = uptimeText(stats.optLong("uptime_s"))

        detectEvents(online, people, objs)
        renderPeople(people)
        renderObjects(objs)
    }

    private fun emojiFor(name: String): String = when (name) {
        "person" -> "🧍"
        "chair" -> "🪑"
        "couch" -> "🛋"
        "bed" -> "🛏"
        "tv" -> "📺"
        "laptop" -> "💻"
        "cell phone" -> "📱"
        "bottle" -> "🧴"
        "cup" -> "☕"
        "book" -> "📖"
        "keyboard" -> "⌨"
        "mouse" -> "🖱"
        "backpack" -> "🎒"
        "potted plant" -> "🪴"
        "clock" -> "🕒"
        "cat" -> "🐱"
        "dog" -> "🐶"
        else -> "📦"
    }

    private fun renderObjects(objs: JSONArray) {
        objectsBox.removeAllViews()
        if (objs.length() == 0) {
            objectsBox.addView(label("Nothing detected yet. Drive the car around!", 13f, MUTED))
            return
        }
        var max = 1
        for (i in 0 until objs.length()) max = Math.max(max, objs.getJSONObject(i).getInt("max_in_view"))
        for (i in 0 until objs.length()) {
            val o = objs.getJSONObject(i)
            val n = o.getInt("max_in_view")
            val name = o.getString("name")
            val row = LinearLayout(this)
            row.orientation = LinearLayout.VERTICAL
            row.setPadding(0, dp(6), 0, dp(6))
            val top = LinearLayout(this)
            top.orientation = LinearLayout.HORIZONTAL
            top.addView(label("${emojiFor(name)}  $name", 14f, TEXT),
                params(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f))
            top.addView(label("×$n", 14f, ACCENT, true))
            row.addView(top)
            val track = FrameLayout(this)
            track.background = rounded(CARD2, 4)
            val fill = View(this)
            val fillBg = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(ACCENT, PURPLE))
            fillBg.cornerRadius = dp(4).toFloat()
            fill.background = fillBg
            val share = n.toFloat() / max.toFloat()
            track.addView(fill, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))
            track.post {
                val lp = fill.layoutParams
                lp.width = Math.max(dp(8), (track.width * share).toInt())
                fill.layoutParams = lp
            }
            row.addView(track, params(ViewGroup.LayoutParams.MATCH_PARENT, dp(6), 4))
            objectsBox.addView(row)
        }
    }

    private fun renderPeople(people: JSONArray) {
        peopleBox.removeAllViews()
        if (people.length() == 0) {
            val c = card()
            c.addView(label("No faces seen yet. Show a face to the car's camera.", 13f, MUTED))
            peopleBox.addView(c)
            return
        }
        for (i in 0 until people.length()) {
            val p = people.getJSONObject(i)
            val id = p.getInt("id")
            val name = p.getString("name")
            val visits = p.getInt("visits")
            val lastSeen = p.getDouble("last_seen")
            val inView = (System.currentTimeMillis() / 1000.0 - lastSeen) < 5

            val row = card()
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setOnClickListener { askName(id, name) }

            val ring = FrameLayout(this)
            val ringBg = GradientDrawable()
            ringBg.shape = GradientDrawable.OVAL
            ringBg.setColor(Color.TRANSPARENT)
            ringBg.setStroke(dp(2), if (inView) GREEN else LINE)
            ring.background = ringBg
            ring.setPadding(dp(4), dp(4), dp(4), dp(4))
            val img = ImageView(this)
            img.scaleType = ImageView.ScaleType.CENTER_CROP
            img.background = circle(CARD2)
            img.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            img.clipToOutline = true
            val bmp = thumbs["${id}_${p.getInt("thumb_v")}"]
            if (bmp != null) img.setImageBitmap(bmp)
            ring.addView(img, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            row.addView(ring, LinearLayout.LayoutParams(dp(72), dp(72)))

            val info = LinearLayout(this)
            info.orientation = LinearLayout.VERTICAL
            info.setPadding(dp(14), 0, 0, 0)
            info.addView(label(name, 16f, TEXT, true))
            val v = if (visits == 1) "1 visit" else "$visits visits"
            info.addView(label("$v · last seen ${ago(lastSeen)}", 12f, MUTED))
            row.addView(info, params(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f))

            if (inView) row.addView(pill("IN VIEW", GREEN))
            peopleBox.addView(row, params(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, if (i == 0) 0 else 8))
        }
    }

    // ---------------------------------------------------------------- activity feed
    private fun detectEvents(online: Boolean, people: JSONArray, objs: JSONArray) {
        val nowVisits = HashMap<Int, Int>()
        val names = HashMap<Int, String>()
        for (i in 0 until people.length()) {
            val p = people.getJSONObject(i)
            nowVisits[p.getInt("id")] = p.getInt("visits")
            names[p.getInt("id")] = p.getString("name")
        }
        val nowObjects = HashSet<String>()
        for (i in 0 until objs.length()) nowObjects.add(objs.getJSONObject(i).getString("name"))

        if (!firstLoad) {
            for ((id, v) in nowVisits) {
                val old = prevVisits[id]
                if (old == null) addEvent("🆕 New person: ${names[id]}", true)
                else if (v > old) addEvent("👋 ${names[id]} is back (visit $v)", true)
            }
            for (n in nowObjects) {
                if (!prevObjects.contains(n)) addEvent("${emojiFor(n)} New object: $n", false)
            }
            if (online != prevOnline) {
                addEvent(if (online) "🟢 Car video connected" else "🔴 Car video lost", false)
            }
        }
        prevVisits = nowVisits
        prevObjects = nowObjects
        prevOnline = online
        firstLoad = false
    }

    private fun addEvent(text: String, showBanner: Boolean) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        events.add(0, Pair(time, text))
        while (events.size > 10) events.removeAt(events.size - 1)
        renderFeed()
        if (showBanner) {
            banner.text = text
            banner.visibility = View.VISIBLE
            ui.removeCallbacks(hideBanner)
            ui.postDelayed(hideBanner, 4000)
        }
    }

    private val hideBanner = Runnable { banner.visibility = View.GONE }

    private fun renderFeed() {
        feedBox.removeAllViews()
        if (events.isEmpty()) {
            feedBox.addView(label("New faces and objects will show up here as they appear.", 13f, MUTED))
            return
        }
        for (e in events) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.setPadding(0, dp(4), 0, dp(4))
            val dotColor = if (e.second.startsWith("\uD83C\uDD95") || e.second.startsWith("\uD83D\uDC4B")) GREEN
                else if (e.second.startsWith("\uD83D\uDD34")) RED else ACCENT
            val dot = View(this)
            dot.background = circle(dotColor)
            val dotLp = LinearLayout.LayoutParams(dp(8), dp(8))
            dotLp.topMargin = dp(5)
            dotLp.marginEnd = dp(10)
            row.addView(dot, dotLp)
            row.addView(label(e.first, 12f, MUTED), LinearLayout.LayoutParams(dp(58), ViewGroup.LayoutParams.WRAP_CONTENT))
            row.addView(label(e.second, 13f, TEXT), params(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f))
            feedBox.addView(row)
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

    // ---------------------------------------------------------------- dialogs
    private fun showMenu() {
        val items = arrayOf("Change server address", "Erase all saved faces and data")
        AlertDialog.Builder(this)
            .setTitle("Settings")
            .setItems(items) { _, which ->
                if (which == 0) askServer() else confirmReset()
            }
            .show()
    }

    private fun askServer() {
        val input = EditText(this)
        input.setText(server)
        input.hint = DEFAULT_SERVER
        AlertDialog.Builder(this)
            .setTitle("Server address (PC running the server)")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val v = input.text.toString().trim().removePrefix("http://").trimEnd('/')
                if (v.isNotEmpty()) {
                    server = v
                    loadStream()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askName(id: Int, current: String) {
        val input = EditText(this)
        input.setText(current)
        AlertDialog.Builder(this)
            .setTitle("Name this person")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val body = JSONObject().put("name", input.text.toString()).toString()
                Thread { try { http("POST", "/api/people/$id/name", body) } catch (e: Exception) { } }.start()
            }
            .setNeutralButton("Forget this face") { _, _ ->
                Thread { try { http("DELETE", "/api/people/$id") } catch (e: Exception) { } }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setTitle("Erase everything?")
            .setMessage("Deletes all stored faces, visit counts, objects and coverage on the server.")
            .setPositiveButton("Erase") { _, _ ->
                Thread { try { http("POST", "/api/reset") } catch (e: Exception) { } }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}

package com.vexora.gtasatrainer

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.*

class OverlayService : Service() {
    private lateinit var wm: WindowManager
    private lateinit var bubble: TextView
    private lateinit var panel: ScrollView
    private lateinit var statusView: TextView
    private lateinit var bubbleLp: WindowManager.LayoutParams
    private lateinit var panelLp: WindowManager.LayoutParams
    private val ui = Handler(Looper.getMainLooper())
    private var hold = 0
    private var running = true

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun bg(color: Int, r: Int) = GradientDrawable().apply { cornerRadius = dp(r).toFloat(); setColor(color) }

    override fun onBind(i: Intent?): IBinder? = null

    private fun lp(w: Int, h: Int, focusable: Boolean) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        if (focusable) WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        // ---- плавающая кнопка ----
        bubble = TextView(this).apply {
            text = "GTA"; setTextColor(Color.WHITE); textSize = 13f; gravity = Gravity.CENTER
            background = bg(0xFF6750A4.toInt(), 28)
        }
        bubbleLp = lp(dp(56), dp(56), false).apply { x = dp(8); y = dp(120) }
        var dx = 0f; var dy = 0f; var sx = 0; var sy = 0; var moved = false
        bubble.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; sx = bubbleLp.x; sy = bubbleLp.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val mx = (e.rawX - dx).toInt(); val my = (e.rawY - dy).toInt()
                    if (Math.abs(mx) > dp(6) || Math.abs(my) > dp(6)) moved = true
                    if (moved) { bubbleLp.x = sx + mx; bubbleLp.y = sy + my; wm.updateViewLayout(bubble, bubbleLp) }
                }
                MotionEvent.ACTION_UP -> if (!moved) togglePanel()
            }
            true
        }
        wm.addView(bubble, bubbleLp)

        // ---- панель ----
        panel = ScrollView(this).apply { background = bg(0xF01C1B22.toInt(), 28); addView(buildPanel()) }
        panelLp = lp(dp(300), dp(440), false).apply { x = dp(72); y = dp(60) }
        panel.visibility = View.GONE

        pingLoop()
    }

    private var panelAdded = false
    private fun togglePanel() {
        if (!panelAdded) { wm.addView(panel, panelLp); panelAdded = true }
        panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    // ---------- UI ----------
    private fun label(t: String) = TextView(this).apply {
        text = t; setTextColor(0xFFCAC4D0.toInt()); textSize = 12f; setPadding(0, dp(12), 0, dp(4))
    }

    private fun button(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; textSize = 12f; setTextColor(Color.WHITE)
        background = bg(0xFF2B2930.toInt(), 16)
        minHeight = 0; minimumHeight = 0; setPadding(dp(10), dp(8), dp(10), dp(8))
        layoutParams = LinearLayout.LayoutParams(-2, dp(40)).apply { marginEnd = dp(6) }
        setOnClickListener { onClick() }
    }

    private fun toggle(name: String, cmd: String) = Switch(this).apply {
        text = name; setTextColor(Color.WHITE); textSize = 15f
        setPadding(0, dp(6), 0, dp(6))
        setOnCheckedChangeListener { _, on -> TrainerClient.send("$cmd ${if (on) 1 else 0}") }
    }

    private fun row(items: List<Pair<String, () -> Unit>>) = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            items.forEach { (t, a) -> addView(button(t, a)) }
        })
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun holdButton(t: String, bit: Int) = Button(this).apply {
        text = t; textSize = 18f; setTextColor(Color.WHITE); isAllCaps = false
        background = bg(0xFF4A4458.toInt(), 18)
        layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) }
        setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { hold = hold or bit; TrainerClient.send("hold $hold"); v.alpha = 0.6f }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { hold = hold and bit.inv(); TrainerClient.send("hold $hold"); v.alpha = 1f }
            }
            true
        }
    }

    private fun veh(name: String, id: Int) = name to { TrainerClient.send("veh $id") }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildPanel(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(16)) }

        statusView = TextView(this).apply { textSize = 13f; setTextColor(0xFFE6E0E9.toInt()); text = "Игра: поиск…" }
        col.addView(statusView)

        col.addView(label("РЕЖИМЫ"))
        col.addView(toggle("Бессмертие", "god"))
        col.addView(toggle("Полёт", "fly"))
        col.addView(toggle("Ноуклип (сквозь стены)", "noclip"))

        col.addView(label("СКОРОСТЬ ПОЛЁТА"))
        col.addView(SeekBar(this).apply {
            max = 50; progress = 10
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { TrainerClient.send("speed ${(p.coerceAtLeast(1)) / 10f}") }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        col.addView(label("ДВИЖЕНИЕ (в машине и на ногах)"))
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(holdButton("▲", 1)); addView(holdButton("▼", 2)); addView(holdButton("⤒", 4)); addView(holdButton("⤓", 8))
        })
        col.addView(TextView(this).apply {
            text = "▲▼ вперёд/назад · ⤒⤓ вверх/вниз. На ногах работает и обычный стик."
            textSize = 10f; setTextColor(0xFF938F99.toInt())
        })

        col.addView(label("ДЕНЬГИ И ЗДОРОВЬЕ"))
        col.addView(row(listOf(
            "+1 млн" to { TrainerClient.send("money 1000000") },
            "+10 млн" to { TrainerClient.send("money 10000000") },
            "+100 млн" to { TrainerClient.send("money 100000000") },
            "Здоровье+броня" to { TrainerClient.send("heal") }
        )))

        col.addView(label("ТАНКИ / ВОЕННАЯ"))
        col.addView(row(listOf(veh("Rhino", 432), veh("Barracks", 433), veh("Patriot", 470), veh("RC Tiger", 564))))
        col.addView(label("ВЕРТОЛЁТЫ"))
        col.addView(row(listOf(veh("Hunter", 425), veh("Seasparrow", 447), veh("Maverick", 487), veh("Cargobob", 548),
            veh("Sparrow", 469), veh("Raindance", 563), veh("Leviathan", 417))))
        col.addView(label("САМОЛЁТЫ"))
        col.addView(row(listOf(veh("Hydra", 520), veh("Rustler", 476), veh("Stuntplane", 513), veh("Dodo", 593),
            veh("Beagle", 511), veh("Shamal", 519), veh("Nevada", 553), veh("AT-400", 577), veh("Andromada", 592), veh("Skimmer", 460))))
        col.addView(label("МАШИНЫ / МОТО"))
        col.addView(row(listOf(veh("Infernus", 411), veh("Bullet", 541), veh("Turismo", 451), veh("Cheetah", 415),
            veh("Sultan", 560), veh("Monster", 556), veh("NRG-500", 522), veh("FCR-900", 521))))

        col.addView(label("ЛЮБОЙ ТРАНСПОРТ ПО ID (400–611)"))
        val edit = EditText(this).apply {
            hint = "ID"; inputType = InputType.TYPE_CLASS_NUMBER; setTextColor(Color.WHITE); setHintTextColor(0xFF938F99.toInt())
            imeOptions = EditorInfo.IME_ACTION_DONE; maxLines = 1
            layoutParams = LinearLayout.LayoutParams(dp(90), -2)
            setOnTouchListener { v, _ ->
                panelLp.flags = panelLp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
                wm.updateViewLayout(panel, panelLp); v.requestFocus(); false
            }
            setOnEditorActionListener { _, _, _ ->
                panelLp.flags = panelLp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                wm.updateViewLayout(panel, panelLp); false
            }
        }
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(edit)
            addView(button("Выдать") {
                val id = edit.text.toString().toIntOrNull()
                if (id != null && id in 400..611) TrainerClient.send("veh $id")
                else Toast.makeText(this@OverlayService, "ID от 400 до 611", Toast.LENGTH_SHORT).show()
            })
        })

        col.addView(Button(this).apply {
            text = "Свернуть"; isAllCaps = false; setTextColor(Color.WHITE)
            background = bg(0xFF6750A4.toInt(), 20)
            layoutParams = LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(16) }
            setOnClickListener { panel.visibility = View.GONE }
        })
        return col
    }

    private fun pingLoop() {
        if (!running) return
        TrainerClient.ping { c, h ->
            ui.post {
                if (::statusView.isInitialized) statusView.text = when {
                    !c -> "Игра: не найдена ✗ (запусти пропатченную GTA SA)"
                    !h -> "Игра: связь есть, хук не встал ✗"
                    else -> "Игра: подключено ✓"
                }
            }
        }
        ui.postDelayed({ pingLoop() }, 2000)
    }

    override fun onDestroy() {
        running = false
        TrainerClient.send("hold 0")
        try { wm.removeView(bubble) } catch (_: Exception) {}
        if (panelAdded) try { wm.removeView(panel) } catch (_: Exception) {}
        super.onDestroy()
    }
}

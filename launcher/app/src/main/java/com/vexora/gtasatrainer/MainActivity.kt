package com.vexora.gtasatrainer

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private val gamePkg = "com.rockstargames.gtasa"
    private lateinit var status: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun btn(text: String, accent: Boolean, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        setTextColor(Color.WHITE)
        textSize = 16f
        background = GradientDrawable().apply {
            cornerRadius = dp(22).toFloat()
            setColor(if (accent) 0xFF6750A4.toInt() else 0xFF2B2930.toInt())
        }
        layoutParams = LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(12) }
        setOnClickListener { onClick() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(0xFF141218.toInt())
            setPadding(dp(24), dp(56), dp(24), dp(24))
        }
        root.addView(TextView(this).apply {
            text = "GTA SA Trainer"; textSize = 28f; setTextColor(Color.WHITE)
        })
        root.addView(TextView(this).apply {
            text = "v2.11.264 · arm64"; textSize = 14f; setTextColor(0xFFCAC4D0.toInt())
        })
        status = TextView(this).apply {
            textSize = 15f; setTextColor(0xFFE6E0E9.toInt())
            setPadding(0, dp(24), 0, dp(8))
        }
        root.addView(status)

        root.addView(btn("1. Разрешить поверх других окон", false) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        root.addView(btn("2. Запустить GTA SA + меню", true) { launch() })
        root.addView(btn("Показать меню", false) { showMenu() })
        root.addView(btn("Скрыть меню", false) { stopService(Intent(this, OverlayService::class.java)) })
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun gameInstalled() = try { packageManager.getPackageInfo(gamePkg, 0); true } catch (e: Exception) { false }

    private fun refreshStatus() {
        val ov = Settings.canDrawOverlays(this)
        status.text = "Оверлей: ${if (ov) "разрешён ✓" else "нет разрешения ✗"}\n" +
            "GTA SA: ${if (gameInstalled()) "установлена ✓" else "не найдена ✗"}\n" +
            "Связь с игрой: смотри в меню (статус сверху)"
    }

    private fun showMenu(): Boolean {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Сначала дай разрешение «поверх других окон»", Toast.LENGTH_LONG).show()
            return false
        }
        startService(Intent(this, OverlayService::class.java))
        return true
    }

    private fun launch() {
        if (!showMenu()) return
        val i = packageManager.getLaunchIntentForPackage(gamePkg)
        if (i == null) {
            Toast.makeText(this, "GTA SA не установлена", Toast.LENGTH_LONG).show()
            return
        }
        startActivity(i)
    }
}

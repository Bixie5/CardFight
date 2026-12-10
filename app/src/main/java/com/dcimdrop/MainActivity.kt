package com.dcimdrop

import android.view.MotionEvent
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Only screen the user ever sees at start: a crayon title and a single PLAY button. */
class MainActivity : Activity() {

    private val mediaPerms: Array<String> =
        if (Build.VERSION.SDK_INT >= 33)
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Link.start(applicationContext)     // phones link from the very first screen
        val d = resources.displayMetrics.density

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = PaperDrawable(d)
        }

        val title = TextView(this).apply {
            text = rainbow("CardFight")
            textSize = 56f
            typeface = Crayon.font
            gravity = Gravity.CENTER
            rotation = -4f
        }
        root.addView(title, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (48 * d).toInt() })

        val play = Button(this).apply {
            text = "PLAY!"
            textSize = 38f
            typeface = Crayon.font
            isAllCaps = false
            setTextColor(Crayon.INK)
            stateListAnimator = null
            background = CrayonDrawable(d, Crayon.GREEN, seed = 3L, thickDp = 4f, radiusDp = 22f)
            rotation = 2f
            setOnClickListener { startActivity(Intent(this@MainActivity, MenuActivity::class.java)) }
        }
        root.addView(play, LinearLayout.LayoutParams((250 * d).toInt(), (116 * d).toInt()))
        setContentView(root)

        val needed = if (Build.VERSION.SDK_INT >= 33)
            mediaPerms + Manifest.permission.POST_NOTIFICATIONS else mediaPerms
        if (needed.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
            requestPermissions(needed, 1)
        } else {
            startTransfer()
        }
    }

    private fun rainbow(s: String): SpannableString {
        val colors = intArrayOf(Crayon.RED, Crayon.ORANGE, Crayon.BLUE, Crayon.GREEN, Crayon.PURPLE)
        val sp = SpannableString(s)
        for (i in s.indices) {
            sp.setSpan(
                ForegroundColorSpan(Crayon.shade(colors[i % colors.size], 0.9f)),
                i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        return sp
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (mediaPerms.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) startTransfer()
    }

    private fun startTransfer() {
        startForegroundService(Intent(this, TransferService::class.java))
    }

    override fun onDestroy() {
        if (isFinishing) stopService(Intent(this, TransferService::class.java))
        super.onDestroy()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        StarTap.onTouch(this, ev)               // hidden star gesture: sees every tap, never consumes it
        return super.dispatchTouchEvent(ev)
    }
}

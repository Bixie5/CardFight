package com.dcimdrop

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Game picker. The phone hosting the hotspot chooses; the other phone follows.
 */
class MenuActivity : Activity(), LinkListener {

    private var d = 1f
    private var linked = false
    private var host = false
    private lateinit var chrome: Chrome
    private lateinit var info: TextView
    private lateinit var picks: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        d = resources.displayMetrics.density
        Link.start(applicationContext)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = PaperDrawable(d)
        }

        val title = TextView(this).apply {
            text = "Pick a game!"
            textSize = 40f
            typeface = Crayon.font
            setTextColor(Crayon.INK)
            gravity = Gravity.CENTER
            rotation = -3f
            // Hidden switch: long-press once on the RECEIVING phone (phone A).
            setOnLongClickListener {
                Role.setReceiver(applicationContext, !Role.isReceiver(applicationContext))
                linked = false
                updateUi()
                Link.reconnect()
                true
            }
        }
        root.addView(title, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (24 * d).toInt() })

        info = TextView(this).apply {
            textSize = 20f
            typeface = Crayon.font
            setTextColor(Crayon.INK)
            gravity = Gravity.CENTER
        }
        root.addView(info, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (28 * d).toInt() })

        picks = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        picks.addView(
            pickButton("Card Duel", Crayon.RED, 61L, -2f, GAME_DUEL),
            LinearLayout.LayoutParams((280 * d).toInt(), (96 * d).toInt()).apply { bottomMargin = (22 * d).toInt() }
        )
        picks.addView(
            pickButton("Memory Match", Crayon.BLUE, 62L, 2f, GAME_MEMORY),
            LinearLayout.LayoutParams((280 * d).toInt(), (96 * d).toInt())
        )
        root.addView(picks, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        chrome = Chrome(this, root)
        setContentView(chrome.root)
        updateUi()
    }

    private fun pickButton(label: String, color: Int, seed: Long, tilt: Float, game: Int): Button =
        Button(this).apply {
            text = label
            textSize = 28f
            typeface = Crayon.font
            isAllCaps = false
            setTextColor(Crayon.INK)
            stateListAnimator = null
            rotation = tilt
            background = CrayonDrawable(d, color, seed = seed, thickDp = 4f, radiusDp = 22f)
            setOnClickListener { choose(game) }
        }

    override fun onResume() {
        super.onResume()
        chrome.start()
        Link.attach(this)
    }

    override fun onPause() {
        Link.detach(this)
        chrome.stop()
        super.onPause()
    }

    override fun onDestroy() {
        if (isFinishing) Link.stop()
        super.onDestroy()
    }

    override fun onLink(host: Boolean) {
        linked = true
        this.host = host
        updateUi()
    }

    override fun onMessage(m: IntArray) {
        if (m[0] == T_PICK && m.size >= 2) launch(m[1])
    }

    private fun updateUi() {
        picks.visibility = if (linked && host) View.VISIBLE else View.GONE
        info.text = when {
            !linked && RelayConfig.enabled -> "Waiting for the other phone...\nBoth phones: open CardFight"
            !linked -> "Waiting for the other phone...\nBoth phones: join the hotspot\nand open CardFight"
            host -> "Choose a game for both players"
            else -> "The other phone is choosing a game..."
        }
    }

    private fun choose(game: Int) {
        Link.send(T_PICK, game)
        launch(game)
    }

    private fun launch(game: Int) {
        Link.detach(this)          // anything that arrives next is held for the game screen
        val target = if (game == GAME_DUEL) GameActivity::class.java else MemoryActivity::class.java
        startActivity(Intent(this, target))
    }
}

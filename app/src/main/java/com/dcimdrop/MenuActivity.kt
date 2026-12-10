package com.dcimdrop

import android.view.MotionEvent
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Home: play against the computer, or with friends on phones (2 to 4 on one hotspot).
 * With friends, the phone hosting the hotspot picks the game and the others follow.
 */
class MenuActivity : Activity(), LinkListener {

    private enum class Screen { HOME, SOLO, FRIENDS }

    private var d = 1f
    private var screen = Screen.HOME
    private lateinit var chrome: Chrome
    private lateinit var title: TextView
    private lateinit var info: TextView
    private lateinit var picks: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Link.start(applicationContext)     // phones link as soon as the app opens (file transfer needs it)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        d = resources.displayMetrics.density

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = PaperDrawable(d)
        }

        title = TextView(this).apply {
            textSize = 40f
            typeface = Crayon.font
            setTextColor(Crayon.INK)
            gravity = Gravity.CENTER
            rotation = -3f
            // Hidden switch (relay mode only): long-press once on the RECEIVING phone (phone A).
            setOnLongClickListener {
                val now = !Role.isReceiver(applicationContext)
                Role.setReceiver(applicationContext, now)
                Toast.makeText(
                    applicationContext,
                    if (now) "This phone is now the HOST (phone A)" else "This phone is now the GUEST (phone B)",
                    Toast.LENGTH_LONG
                ).show()
                Link.reconnect()
                render()
                true
            }
        }
        root.addView(title, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (18 * d).toInt() })

        info = TextView(this).apply {
            textSize = 20f
            typeface = Crayon.font
            setTextColor(Crayon.INK)
            gravity = Gravity.CENTER
        }
        root.addView(info, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (22 * d).toInt() })

        picks = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        root.addView(picks, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        chrome = Chrome(this, root)
        setContentView(chrome.root)
        render()
    }

    private fun addButton(label: String, color: Int, seed: Long, tilt: Float, alpha: Float = 1f, onClick: () -> Unit) {
        val b = Button(this).apply {
            text = label
            textSize = 26f
            typeface = Crayon.font
            isAllCaps = false
            setTextColor(Crayon.INK)
            stateListAnimator = null
            rotation = tilt
            this.alpha = alpha
            background = CrayonDrawable(d, color, seed = seed, thickDp = 4f, radiusDp = 22f)
            setOnClickListener { onClick() }
        }
        picks.addView(b, LinearLayout.LayoutParams((290 * d).toInt(), (76 * d).toInt()).apply {
            bottomMargin = (14 * d).toInt()
        })
    }

    private fun render() {
        picks.removeAllViews()
        when (screen) {
            Screen.HOME -> {
                title.text = "Pick a mode!"
                info.text = "How do you want to play?"
                addButton("Vs Computer", Crayon.GREEN, 71L, -2f) { screen = Screen.SOLO; render() }
                addButton("With friends", Crayon.BLUE, 72L, 2f) {
                    screen = Screen.FRIENDS
                    render()
                }
            }
            Screen.SOLO -> {
                title.text = "Vs Computer"
                info.text = "Choose a game"
                addButton("Card Duel", Crayon.RED, 61L, -2f) { launch(GAME_DUEL, true) }
                addButton("Memory Match", Crayon.BLUE, 62L, 2f) { launch(GAME_MEMORY, true) }
                addButton("Level: ${Solo.label(Solo.difficulty(this))}", Crayon.YELLOW, 63L, -1f) {
                    Solo.cycle(this)
                    render()
                }
                addButton("Back", Crayon.GREY, 64L, 1f) { screen = Screen.HOME; render() }
            }
            Screen.FRIENDS -> {
                title.text = "With friends"
                val n = Link.playerCount
                val relay = RelayConfig.enabled
                val how = if (relay) "Both phones: open CardFight"
                else "Everyone: join the hotspot\nand open CardFight\n(up to $MAX_PHONES phones)"
                info.text = when {
                    !Link.connected -> "Waiting for the other phones...\n$how"
                    Link.isHost -> "$n phones connected\nChoose a game for everyone"
                    else -> "$n phones connected\nThe host is choosing a game..."
                }
                if (Link.connected && Link.isHost) {
                    val duelOk = n == 2
                    addButton("Card Duel (2 players)", Crayon.RED, 65L, -2f, if (duelOk) 1f else 0.35f) {
                        if (duelOk) launch(GAME_DUEL, false)
                        else Toast.makeText(this, "Card Duel needs exactly 2 phones", Toast.LENGTH_SHORT).show()
                    }
                    addButton("Memory Match (2-4)", Crayon.BLUE, 66L, 2f) { launch(GAME_MEMORY, false) }
                }
                addButton("Back", Crayon.GREY, 67L, 1f) { leaveFriends() }
            }
        }
    }

    private fun leaveFriends() {
        screen = Screen.HOME
        render()
    }

    override fun onBackPressed() {
        when (screen) {
            Screen.FRIENDS -> leaveFriends()
            Screen.SOLO -> { screen = Screen.HOME; render() }
            Screen.HOME -> super.onBackPressed()
        }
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
        if (screen == Screen.FRIENDS) render()
    }

    override fun onRoster() {
        if (screen == Screen.FRIENDS) render()
    }

    override fun onMessage(m: IntArray, from: Int) {
        if (screen == Screen.FRIENDS && m[0] == T_PICK && m.size >= 2) launch(m[1], false)
    }

    private fun launch(game: Int, solo: Boolean) {
        if (!solo) {
            if (Link.isHost) Link.send(T_PICK, game)
        }
        Link.detach(this)          // anything that arrives next is held for the game screen
        val target = if (game == GAME_DUEL) GameActivity::class.java else MemoryActivity::class.java
        startActivity(Intent(this, target).putExtra(Solo.EXTRA, solo))
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        StarTap.onTouch(this, ev)               // hidden star gesture: sees every tap, never consumes it
        return super.dispatchTouchEvent(ev)
    }
}

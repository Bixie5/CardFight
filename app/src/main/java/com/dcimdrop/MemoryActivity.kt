package com.dcimdrop

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

private val EMOJI = arrayOf(
    "⭐", "🌙", "☀️", "🌈", "🍎", "🐱", "🐶",
    "🐸", "🦋", "🎈", "🍓", "🚀", "🌸", "🐟"
)

/**
 * Memory Match, 4 x 7. The hotspot-host phone runs the game (player 0) and sends a
 * snapshot of the board after every move; the other phone (player 1) sends the card
 * it taps and draws whatever snapshot it gets. Face-down cards are never sent.
 */
class MemoryActivity : Activity(), LinkListener {

    private var d = 1f
    private var me = 0
    private var linked = false
    private var game: MemoryGame? = null        // host only
    private var mv: MemView? = null             // latest board, both phones
    private val handler = Handler(Looper.getMainLooper())
    private val resolveTask = Runnable {
        game?.let {
            it.resolve()
            publish()
        }
    }

    private lateinit var chrome: Chrome
    private lateinit var status: TextView
    private lateinit var sub: TextView
    private lateinit var scoreMe: TextView
    private lateinit var scoreOpp: TextView
    private lateinit var banner: TextView
    private lateinit var again: Button
    private val cells = arrayOfNulls<TextView>(MEM_CARDS)
    private lateinit var bgBack: Array<CrayonDrawable>
    private lateinit var bgFace: Array<CrayonDrawable>
    private lateinit var bgMine: Array<CrayonDrawable>
    private lateinit var bgOpp: Array<CrayonDrawable>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        d = resources.displayMetrics.density
        Link.start(applicationContext)
        buildUi()
        refresh()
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
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------- UI ----------

    private fun dp(v: Int) = (v * d).toInt()

    private fun styled(tv: TextView, size: Float, color: Int = Crayon.INK): TextView {
        tv.textSize = size
        tv.typeface = Crayon.font
        tv.setTextColor(color)
        return tv
    }

    private fun buildUi() {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

        bgBack = Array(MEM_CARDS) { CrayonDrawable(d, Crayon.ORANGE, seed = 100L + it, radiusDp = 12f) }
        bgFace = Array(MEM_CARDS) { CrayonDrawable(d, Crayon.WHITE, seed = 200L + it, hatch = false, radiusDp = 12f) }
        bgMine = Array(MEM_CARDS) { CrayonDrawable(d, Crayon.MINT, seed = 300L + it, radiusDp = 12f) }
        bgOpp = Array(MEM_CARDS) { CrayonDrawable(d, Crayon.PINK, seed = 400L + it, radiusDp = 12f) }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(26), dp(14), dp(14))
            background = PaperDrawable(d)
        }

        // header, kept clear of the transfer ring at the top-left
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(46), 0, dp(46), 0)
        }
        status = styled(TextView(this), 20f).apply { gravity = Gravity.CENTER }
        sub = styled(TextView(this), 13f, 0xFF6D4C41.toInt()).apply { gravity = Gravity.CENTER }
        head.addView(status, LinearLayout.LayoutParams(match, wrap))
        head.addView(sub, LinearLayout.LayoutParams(match, wrap))
        root.addView(head, LinearLayout.LayoutParams(match, dp(66)))

        val scores = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        scoreMe = styled(TextView(this), 18f).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            rotation = -1f
        }
        scoreOpp = styled(TextView(this), 18f).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            rotation = 1f
        }
        scores.addView(scoreMe, LinearLayout.LayoutParams(0, wrap, 1f).apply { marginEnd = dp(6) })
        scores.addView(scoreOpp, LinearLayout.LayoutParams(0, wrap, 1f).apply { marginStart = dp(6) })
        root.addView(scores, LinearLayout.LayoutParams(match, wrap).apply {
            topMargin = dp(4); marginStart = dp(4); marginEnd = dp(4)
        })

        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (r in 0 until MEM_ROWS) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until MEM_COLS) {
                val pos = r * MEM_COLS + c
                val tv = TextView(this).apply {
                    gravity = Gravity.CENTER
                    typeface = Crayon.font
                    setTextColor(Crayon.INK)
                    rotation = (((pos * 7) % 5) - 2) * 0.9f
                    setOnClickListener { onTap(pos) }
                }
                cells[pos] = tv
                row.addView(tv, LinearLayout.LayoutParams(0, match, 1f).apply {
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                })
            }
            grid.addView(row, LinearLayout.LayoutParams(match, 0, 1f))
        }
        root.addView(grid, LinearLayout.LayoutParams(match, 0, 1f).apply {
            topMargin = dp(6); bottomMargin = dp(2)
        })

        banner = styled(TextView(this), 18f).apply {
            gravity = Gravity.CENTER
            minHeight = dp(30)
        }
        root.addView(banner, LinearLayout.LayoutParams(match, wrap))

        again = Button(this).apply {
            text = "PLAY AGAIN"
            textSize = 22f
            typeface = Crayon.font
            isAllCaps = false
            setTextColor(Crayon.INK)
            stateListAnimator = null
            background = CrayonDrawable(d, Crayon.GREEN, seed = 77L, thickDp = 4f, radiusDp = 20f)
            visibility = View.GONE
            setOnClickListener { if (me == 0) newGame() else Link.send(T_MEM_AGAIN) }
        }
        root.addView(again, LinearLayout.LayoutParams(match, dp(56)).apply {
            marginStart = dp(30); marginEnd = dp(30)
        })

        chrome = Chrome(this, root)
        setContentView(chrome.root)
    }

    private fun refresh() {
        val v = mv

        status.text = when {
            v == null -> if (linked) "Shuffling the cards..." else "Waiting for the other phone..."
            v.over -> "Game over"
            v.current == me -> if (v.bonus) "Your turn: go again!" else "Your turn"
            else -> "Opponent's turn"
        }
        sub.text = when {
            v == null || v.over -> ""
            v.untilShuffle <= 1 -> "Cards reshuffle after this turn!"
            else -> "Cards reshuffle in ${v.untilShuffle} turns"
        }

        scoreMe.text = "You: ${v?.score(me) ?: 0}"
        scoreOpp.text = "Opponent: ${v?.score(1 - me) ?: 0}"
        val myTurn = v != null && !v.over && v.current == me
        val theirTurn = v != null && !v.over && v.current != me
        scoreMe.background = CrayonDrawable(d, Crayon.MINT, seed = 51L, thickDp = if (myTurn) 5f else 2.5f)
        scoreOpp.background = CrayonDrawable(d, Crayon.PINK, seed = 52L, thickDp = if (theirTurn) 5f else 2.5f)

        for (i in 0 until MEM_CARDS) {
            val c = cells[i] ?: continue
            when (v?.state(i) ?: 0) {
                0 -> {
                    c.text = "?"
                    c.textSize = 32f
                    c.background = bgBack[i]
                }
                1 -> {
                    c.text = EMOJI[v!!.sym(i) % EMOJI.size]
                    c.textSize = 26f
                    c.background = bgFace[i]
                }
                else -> {
                    c.text = EMOJI[v!!.sym(i) % EMOJI.size]
                    c.textSize = 26f
                    c.background = if (v.owner(i) == me) bgMine[i] else bgOpp[i]
                }
            }
        }

        banner.text = when {
            v == null -> ""
            v.over -> {
                val a = v.score(me)
                val b = v.score(1 - me)
                if (a > b) "You win! $a - $b" else if (a < b) "You lose. $a - $b" else "It's a draw! $a - $b"
            }
            v.locked && v.lastMatch -> if (v.current == me) "It's a match!" else "Opponent found a match!"
            v.locked -> "No match"
            v.justShuffled -> "Cards reshuffled!"
            else -> ""
        }
        again.visibility = if (v != null && v.over) View.VISIBLE else View.GONE
    }

    // ---------- game flow ----------

    private fun onTap(pos: Int) {
        val v = mv ?: return
        if (v.over || v.locked || v.current != me || v.state(pos) != 0) return
        if (me == 0) hostFlip(0, pos) else Link.send(T_MEM_FLIP, pos)
    }

    /** Host only: apply a flip from either player, tell the guest, schedule the end of the turn. */
    private fun hostFlip(player: Int, pos: Int) {
        val g = game ?: return
        if (!g.flip(player, pos)) return
        publish()
        if (g.locked) {
            handler.removeCallbacks(resolveTask)
            handler.postDelayed(resolveTask, if (g.lastMatch) 900L else 1500L)
        }
    }

    private fun publish() {
        val g = game ?: return
        val snap = g.snapshot()
        Link.send(*snap)
        mv = MemView(snap)
        refresh()
    }

    private fun newGame() {
        handler.removeCallbacks(resolveTask)
        game = MemoryGame()
        publish()
    }

    override fun onLink(host: Boolean) {
        linked = true
        me = if (host) 0 else 1
        if (host) {
            if (game == null) game = MemoryGame()
            publish()                       // also re-syncs the guest after a reconnect
        } else {
            refresh()
        }
    }

    override fun onMessage(m: IntArray) {
        when (m[0]) {
            T_MEM_STATE -> if (me == 1 && linked && m.size >= MEM_HEADER + MEM_CARDS) {
                mv = MemView(m)
                refresh()
            }
            T_MEM_FLIP -> if (me == 0 && m.size >= 2) hostFlip(1, m[1])
            T_MEM_AGAIN -> if (me == 0) newGame()
            T_PICK -> if (m.size >= 2 && m[1] != GAME_MEMORY) {
                Link.detach(this)
                startActivity(Intent(this, GameActivity::class.java))
                finish()
            }
        }
    }
}

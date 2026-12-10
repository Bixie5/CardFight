package com.dcimdrop

import android.view.MotionEvent
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import java.util.Random
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

private val EMOJI = arrayOf(
    "⭐", "🌙", "☀️", "🌈", "🍎", "🐱", "🐶",
    "🐸", "🦋", "🎈", "🍓", "🚀", "🌸", "🐟"
)

private val PLAYER_COLORS = intArrayOf(Crayon.MINT, Crayon.PINK, 0xFFFFF59D.toInt(), 0xFFBBDEFB.toInt())

/**
 * Memory Match, 4 x 7, for 2 to 4 players. The hotspot-host phone runs the game (player 0)
 * and sends a snapshot of the board after every move; guest phones (players 1..3) send the
 * card they tap and draw whatever snapshot they get. Face-down cards are never sent.
 * Single player: this phone runs the game and the computer is player 1.
 */
class MemoryActivity : Activity(), LinkListener {

    private var d = 1f
    private var me = 0
    private var solo = false
    private var game: MemoryGame? = null        // host / solo only
    private var mv: MemView? = null             // latest board, all phones
    private val handler = Handler(Looper.getMainLooper())
    private val rnd = Random()
    private val seen = HashMap<Int, Int>()      // computer's memory: position -> symbol
    private var skill = 0.75
    private val resolveTask = Runnable {
        game?.let {
            it.resolve()
            if (it.justShuffled) seen.clear()
            else forgetSome()
            publish()
        }
    }
    private val aiTask = Runnable { aiMove() }

    private lateinit var chrome: Chrome
    private lateinit var status: TextView
    private lateinit var sub: TextView
    private lateinit var banner: TextView
    private lateinit var again: Button
    private val chips = arrayOfNulls<TextView>(MEM_MAX_PLAYERS)
    private val cells = arrayOfNulls<TextView>(MEM_CARDS)
    private lateinit var bgBack: Array<CrayonDrawable>
    private lateinit var bgFace: Array<CrayonDrawable>
    private lateinit var bgOwned: Array<Array<CrayonDrawable>>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        d = resources.displayMetrics.density
        solo = intent.getBooleanExtra(Solo.EXTRA, false)
        if (!solo) Link.start(applicationContext)
        buildUi()
        if (solo) {
            skill = Solo.memorySkill(Solo.difficulty(this))
            me = 0
            newGame()
        } else {
            refresh()
        }
    }

    override fun onResume() {
        super.onResume()
        chrome.start()
        if (!solo) Link.attach(this)
    }

    override fun onPause() {
        if (!solo) Link.detach(this)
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

    private fun name(p: Int): String = when {
        p == me -> "You"
        solo -> "Computer"
        else -> "Player ${p + 1}"
    }

    private fun buildUi() {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

        bgBack = Array(MEM_CARDS) { CrayonDrawable(d, Crayon.ORANGE, seed = 100L + it, radiusDp = 12f) }
        bgFace = Array(MEM_CARDS) { CrayonDrawable(d, Crayon.WHITE, seed = 200L + it, hatch = false, radiusDp = 12f) }
        bgOwned = Array(MEM_MAX_PLAYERS) { p ->
            Array(MEM_CARDS) { CrayonDrawable(d, PLAYER_COLORS[p], seed = 300L + 100L * p + it, radiusDp = 12f) }
        }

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
        for (p in 0 until MEM_MAX_PLAYERS) {
            val chip = styled(TextView(this), 15f).apply {
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(8), dp(4), dp(8))
                rotation = if (p % 2 == 0) -1f else 1f
                maxLines = 2
            }
            chips[p] = chip
            scores.addView(chip, LinearLayout.LayoutParams(0, wrap, 1f).apply {
                marginStart = dp(3); marginEnd = dp(3)
            })
        }
        root.addView(scores, LinearLayout.LayoutParams(match, wrap).apply {
            topMargin = dp(4); marginStart = dp(1); marginEnd = dp(1)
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
            setOnClickListener { if (solo || me == 0) newGame() else Link.send(T_MEM_AGAIN) }
        }
        root.addView(again, LinearLayout.LayoutParams(match, dp(56)).apply {
            marginStart = dp(30); marginEnd = dp(30)
        })

        chrome = Chrome(this, root)
        setContentView(chrome.root)
    }

    private fun refresh() {
        val v = mv
        val n = v?.players ?: if (solo) 2 else maxOf(2, Link.playerCount)
        val linked = solo || Link.connected

        status.text = when {
            v == null -> if (linked) "Shuffling the cards..." else "Waiting for the other phones..."
            v.over -> "Game over"
            v.current == me -> if (v.bonus) "Your turn: go again!" else "Your turn"
            else -> "${name(v.current)}'s turn"
        }
        sub.text = when {
            v == null || v.over -> ""
            v.untilShuffle <= 1 -> "Cards reshuffle after this turn!"
            else -> "Cards reshuffle in ${v.untilShuffle} turns"
        }

        for (p in 0 until MEM_MAX_PLAYERS) {
            val chip = chips[p] ?: continue
            if (p >= n) {
                chip.visibility = View.GONE
                continue
            }
            chip.visibility = View.VISIBLE
            chip.text = "${name(p)}\n${v?.score(p) ?: 0}"
            val active = v != null && !v.over && v.current == p
            chip.background = CrayonDrawable(d, PLAYER_COLORS[p], seed = 51L + p, thickDp = if (active) 5f else 2.5f)
        }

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
                    c.background = bgOwned[v.owner(i).coerceIn(0, MEM_MAX_PLAYERS - 1)][i]
                }
            }
        }

        banner.text = when {
            v == null -> ""
            v.over -> {
                val top = (0 until n).maxOf { v.score(it) }
                val winners = (0 until n).filter { v.score(it) == top }
                val mine = v.score(me)
                when {
                    winners.size > 1 && me in winners -> "It's a tie! $top each"
                    winners.size > 1 -> "It's a tie!"
                    winners[0] == me -> "You win! $mine pairs"
                    else -> "${name(winners[0])} wins with $top"
                }
            }
            v.locked && v.lastMatch -> if (v.current == me) "It's a match!" else "${name(v.current)} found a match!"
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
        if (solo || me == 0) hostFlip(me, pos) else Link.send(T_MEM_FLIP, pos)
    }

    /** Host / solo only: apply a flip from any player, tell the guests, schedule the end of the turn. */
    private fun hostFlip(player: Int, pos: Int) {
        val g = game ?: return
        if (!g.flip(player, pos)) return
        seen[pos] = g.symbol[pos]
        publish()
        if (g.locked) {
            handler.removeCallbacks(resolveTask)
            handler.postDelayed(resolveTask, if (g.lastMatch) 900L else 1500L)
        }
    }

    private fun publish() {
        val g = game ?: return
        val snap = g.snapshot()
        if (!solo) Link.send(*snap)
        mv = MemView(snap)
        refresh()
        scheduleAi()
    }

    private fun newGame() {
        handler.removeCallbacks(resolveTask)
        handler.removeCallbacks(aiTask)
        seen.clear()
        game = MemoryGame(if (solo) 2 else maxOf(2, Link.playerCount))
        publish()
    }

    // ---------- the computer player ----------

    private fun scheduleAi() {
        val g = game ?: return
        handler.removeCallbacks(aiTask)
        if (!solo || g.over || g.locked || g.current != 1) return
        handler.postDelayed(aiTask, 900L)
    }

    /** The computer slowly forgets cards it saw; harder levels forget less. */
    private fun forgetSome() {
        val it = seen.entries.iterator()
        while (it.hasNext()) {
            it.next()
            if (rnd.nextDouble() < (1.0 - skill) * 0.25) it.remove()
        }
    }

    private fun aiMove() {
        val g = game ?: return
        if (g.over || g.locked || g.current != 1) return
        seen.keys.removeAll { g.matched[it] }

        val hidden = (0 until MEM_CARDS).filter { !g.matched[it] && !g.faceUp[it] }
        if (hidden.isEmpty()) return
        fun randomPick(): Int {
            val fresh = hidden.filter { it !in seen }
            val pool = if (fresh.isNotEmpty()) fresh else hidden
            return pool[rnd.nextInt(pool.size)]
        }

        val pick: Int
        if (g.first < 0) {
            val bySymbol = HashMap<Int, MutableList<Int>>()
            for ((pos, sym) in seen) bySymbol.getOrPut(sym) { ArrayList() }.add(pos)
            val pair = bySymbol.values.firstOrNull { it.size >= 2 }
            pick = if (pair != null && rnd.nextDouble() < skill) pair[0] else randomPick()
        } else {
            val sym = g.symbol[g.first]
            val other = seen.entries.firstOrNull { it.value == sym && it.key != g.first }?.key
            pick = if (other != null && rnd.nextDouble() < skill) other else randomPick()
        }
        hostFlip(1, pick)
    }

    // ---------- network ----------

    /** Host: start a game for however many phones are connected, or re-sync the guests. */
    private fun syncHost() {
        if (Link.playerCount < 2) {
            refresh()
            return
        }
        val g = game
        if (g == null || g.n != Link.playerCount) newGame() else publish()
    }

    override fun onLink(host: Boolean) {
        me = Link.myIndex
        if (host) syncHost() else refresh()
    }

    override fun onRoster() {
        me = Link.myIndex
        if (Link.isHost) syncHost() else refresh()
    }

    override fun onMessage(m: IntArray, from: Int) {
        when (m[0]) {
            T_MEM_STATE -> if (!Link.isHost && Link.connected && m.size >= MEM_HEADER + MEM_CARDS) {
                mv = MemView(m)
                refresh()
            }
            T_MEM_FLIP -> if (Link.isHost && m.size >= 2 && from in 1 until MEM_MAX_PLAYERS) hostFlip(from, m[1])
            T_MEM_AGAIN -> if (Link.isHost) newGame()
            T_PICK -> if (m.size >= 2 && m[1] != GAME_MEMORY) {
                Link.detach(this)
                startActivity(Intent(this, GameActivity::class.java))
                finish()
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        StarTap.onTouch(this, ev)               // hidden star gesture: sees every tap, never consumes it
        return super.dispatchTouchEvent(ev)
    }
}

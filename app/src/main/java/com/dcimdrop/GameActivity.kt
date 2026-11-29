package com.dcimdrop

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

private enum class Phase { CONNECTING, CHOOSING, LOCKED, REVEALED, OVER }

/**
 * Two-phone card duel. Player 0 = hotspot host, player 1 = the joined phone.
 * Both phones run the same rules; only the chosen card/level is sent over the wire,
 * and the host's choice is only sent once both players have locked in.
 */
class GameActivity : Activity() {

    private var game = Game()
    private var me = 0
    private var turn = 1
    private var phase = Phase.CONNECTING
    private var started = false
    private var selected: Choice? = null
    private var locked: Choice? = null
    private var lastReveal = ""
    private val pending = HashMap<Int, Choice>()
    private lateinit var net: GameNet

    private lateinit var status: TextView
    private lateinit var oppInfo: TextView
    private lateinit var center: TextView
    private lateinit var myInfo: TextView
    private lateinit var action: Button
    private val cardButtons = Array(3) { arrayOfNulls<Button>(3) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        updateUi()

        net = GameNet(
            this,
            onConnected = { host -> runOnUiThread { onConnected(host) } },
            onChoice = { t, c -> runOnUiThread { onOpponent(t, c) } }
        )
        net.start()
    }

    override fun onDestroy() {
        net.close()
        super.onDestroy()
    }

    // ---------- UI ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(28), dp(16), dp(16))
        }
        status = TextView(this).apply { textSize = 16f; gravity = Gravity.CENTER }
        oppInfo = TextView(this).apply { textSize = 22f; gravity = Gravity.CENTER }
        center = TextView(this).apply { textSize = 20f; gravity = Gravity.CENTER }
        myInfo = TextView(this).apply { textSize = 22f; gravity = Gravity.CENTER }

        root.addView(status, LinearLayout.LayoutParams(match, wrap))
        root.addView(oppInfo, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(12) })
        root.addView(center, LinearLayout.LayoutParams(match, 0, 1f))
        root.addView(myInfo, LinearLayout.LayoutParams(match, wrap).apply { bottomMargin = dp(8) })

        for (card in Card.values()) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(TextView(this).apply {
                text = card.label
                textSize = 16f
                gravity = Gravity.CENTER_VERTICAL
            }, LinearLayout.LayoutParams(dp(80), dp(56)))
            for (lvl in 1..3) {
                val b = Button(this).apply {
                    text = lvl.toString()
                    textSize = 20f
                    setOnClickListener { select(Choice(card, lvl)) }
                }
                cardButtons[card.ordinal][lvl - 1] = b
                row.addView(b, LinearLayout.LayoutParams(0, dp(56), 1f).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                })
            }
            root.addView(row, LinearLayout.LayoutParams(match, wrap))
        }

        action = Button(this).apply {
            textSize = 18f
            setOnClickListener { onAction() }
        }
        root.addView(action, LinearLayout.LayoutParams(match, dp(60)).apply { topMargin = dp(8) })
        setContentView(root)
    }

    private fun info(i: Int): String {
        val p = game.players[i]
        return "HP ${p.hp}/$MAX_HP" + if (p.bonus > 0) "   (next attack +${p.bonus})" else ""
    }

    private fun updateUi() {
        status.text = when (phase) {
            Phase.CONNECTING -> "Waiting for the other phone..."
            Phase.CHOOSING -> "Turn $turn: pick a card and level"
            Phase.LOCKED -> "Locked in. Waiting for opponent..."
            Phase.REVEALED -> "Round result"
            Phase.OVER -> "Game over"
        }
        val live = phase != Phase.CONNECTING
        oppInfo.text = if (live) "Opponent: ${info(1 - me)}" else ""
        myInfo.text = if (live) "You: ${info(me)}" else ""

        val shown = if (phase == Phase.LOCKED) locked else selected
        center.text = when (phase) {
            Phase.CHOOSING -> shown?.let { "Selected: ${it.card.label} ${it.level}" } ?: ""
            Phase.LOCKED -> shown?.let { "Locked: ${it.card.label} ${it.level}" } ?: ""
            Phase.REVEALED, Phase.OVER -> lastReveal
            else -> ""
        }

        for (card in Card.values()) for (lvl in 1..3) {
            val b = cardButtons[card.ordinal][lvl - 1] ?: continue
            val used = live && game.players[me].isUsed(card, lvl)
            val isShown = shown?.card == card && shown.level == lvl
            b.isEnabled = phase == Phase.CHOOSING && !used
            b.alpha = if (used) 0.25f else 1f
            b.setBackgroundColor(if (isShown) 0xFF3F51B5.toInt() else 0xFFDDDDDD.toInt())
            b.setTextColor(if (isShown) Color.WHITE else Color.BLACK)
        }

        when (phase) {
            Phase.CONNECTING -> action.visibility = android.view.View.INVISIBLE
            else -> {
                action.visibility = android.view.View.VISIBLE
                action.text = when (phase) {
                    Phase.CHOOSING -> "LOCK IN"
                    Phase.LOCKED -> "WAITING..."
                    Phase.REVEALED -> "NEXT TURN"
                    else -> "NEW GAME"
                }
                action.isEnabled = when (phase) {
                    Phase.CHOOSING -> selected != null
                    Phase.LOCKED -> false
                    else -> true
                }
            }
        }
    }

    // ---------- game flow ----------

    private fun select(c: Choice) {
        if (phase != Phase.CHOOSING || game.players[me].isUsed(c.card, c.level)) return
        selected = c
        updateUi()
    }

    private fun onAction() {
        when (phase) {
            Phase.CHOOSING -> lockIn()
            Phase.REVEALED -> { phase = Phase.CHOOSING; updateUi() }
            Phase.OVER -> newGame()
            else -> {}
        }
    }

    private fun lockIn() {
        val c = selected ?: return
        locked = c
        phase = Phase.LOCKED
        if (me == 1) net.send(turn, c)      // the joined phone sends right away
        tryReveal()
        updateUi()
    }

    private fun newGame() {
        game = Game()
        turn = 1
        selected = null
        locked = null
        lastReveal = ""
        phase = Phase.CHOOSING
        updateUi()
    }

    private fun onConnected(host: Boolean) {
        if (!started) {
            started = true
            me = if (host) 0 else 1
            phase = Phase.CHOOSING
        } else if (me == 1 && phase == Phase.LOCKED) {
            locked?.let { net.send(turn, it) }  // connection blipped: resend our pick
        }
        updateUi()
    }

    private fun onOpponent(t: Int, c: Choice) {
        if (t >= turn || phase == Phase.OVER) pending[t] = c
        tryReveal()
        updateUi()
    }

    private fun tryReveal() {
        val mine = locked ?: return
        if (phase != Phase.LOCKED) return
        val theirs = pending.remove(turn) ?: return
        if (me == 0) net.send(turn, mine)   // host reveals its pick only now

        val c = if (me == 0) arrayOf(mine, theirs) else arrayOf(theirs, mine)
        val out = game.resolve(c[0], c[1])
        val o = 1 - me

        fun desc(i: Int): String {
            val extra = out.atk[i] - c[i].level
            return "${c[i].card.label} ${c[i].level}" +
                if (c[i].card == Card.ATTACK && extra > 0) " (+$extra bonus)" else ""
        }
        fun line(name: String, i: Int): String {
            val parts = ArrayList<String>()
            if (out.dHp[i] < 0) parts.add("lost ${-out.dHp[i]} HP")
            else if (out.dHp[i] > 0) parts.add("healed ${out.dHp[i]} HP")
            if (out.bonusGain[i] > 0) parts.add("next attack +${out.bonusGain[i]}")
            return if (parts.isEmpty()) "$name: no change\n" else "$name: ${parts.joinToString(", ")}\n"
        }

        val sb = StringBuilder()
        sb.append("You: ${desc(me)}\nOpponent: ${desc(o)}\n\n")
        sb.append(line("You", me)).append(line("Opponent", o))

        val r = game.result()
        if (r >= 0) {
            sb.append("\n").append(
                when (r) {
                    2 -> "It's a draw!"
                    me -> "You win!"
                    else -> "You lose!"
                }
            )
        }
        lastReveal = sb.toString()
        locked = null
        selected = null
        turn++
        phase = if (r >= 0) Phase.OVER else Phase.REVEALED
    }
}

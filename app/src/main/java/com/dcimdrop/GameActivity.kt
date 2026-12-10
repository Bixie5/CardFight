package com.dcimdrop

import android.view.MotionEvent
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

private enum class Phase { CONNECTING, CHOOSING, LOCKED, REVEALED, OVER }

/**
 * Card Duel, drawn like a child's crayon picture.
 * Player 0 = hotspot host, player 1 = the joined phone.
 * Both phones run the same rules; only the chosen card/level is sent over the wire,
 * and the host's choice is only sent once both players have locked in.
 */
class GameActivity : Activity(), LinkListener {

    private var game = Game()
    private var me = 0
    private var turn = 1
    private var phase = Phase.CONNECTING
    private var started = false
    private var solo = false
    private val opp: String get() = if (solo) "Computer" else "Opponent"
    private var selected: Choice? = null
    private var locked: Choice? = null
    private var lastReveal = ""
    private val pending = HashMap<Int, Choice>()
    private var d = 1f

    private lateinit var chrome: Chrome
    private lateinit var status: TextView
    private lateinit var oppInfo: TextView
    private lateinit var center: TextView
    private lateinit var myInfo: TextView
    private lateinit var action: Button
    private val cardButtons = Array(3) { arrayOfNulls<Button>(3) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        d = resources.displayMetrics.density
        solo = intent.getBooleanExtra(Solo.EXTRA, false)
        if (!solo) Link.start(applicationContext)
        buildUi()
        if (solo) {
            started = true
            me = 0
            phase = Phase.CHOOSING
        }
        updateUi()
    }

    override fun onResume() {
        super.onResume()
        chrome.start()
        if (!solo) Link.attach(this)
    }

    override fun onPause() {
        Link.detach(this)
        chrome.stop()
        super.onPause()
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
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(26), dp(14), dp(14))
            background = PaperDrawable(d)
        }

        status = styled(TextView(this), 18f).apply { gravity = Gravity.CENTER }
        root.addView(status, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(2) })

        oppInfo = styled(TextView(this), 19f).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = CrayonDrawable(d, Crayon.PINK, seed = 11L)
            rotation = -1f
        }
        root.addView(oppInfo, LinearLayout.LayoutParams(match, wrap).apply {
            topMargin = dp(8); marginStart = dp(6); marginEnd = dp(6)
        })

        center = styled(TextView(this), 20f).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setLineSpacing(0f, 1.1f)
            background = CrayonDrawable(d, Crayon.WHITE, seed = 21L, hatch = false, radiusDp = 20f)
            rotation = 0.8f
        }
        root.addView(center, LinearLayout.LayoutParams(match, 0, 1f).apply {
            topMargin = dp(10); bottomMargin = dp(10); marginStart = dp(4); marginEnd = dp(4)
        })

        myInfo = styled(TextView(this), 19f).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = CrayonDrawable(d, Crayon.MINT, seed = 31L)
            rotation = 1f
        }
        root.addView(myInfo, LinearLayout.LayoutParams(match, wrap).apply {
            bottomMargin = dp(8); marginStart = dp(6); marginEnd = dp(6)
        })

        for (card in Card.values()) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(
                styled(TextView(this), 20f, Crayon.shade(Crayon.cardColor(card), 0.75f)).apply {
                    text = card.label
                    gravity = Gravity.CENTER_VERTICAL
                },
                LinearLayout.LayoutParams(dp(82), dp(58))
            )
            for (lvl in 1..3) {
                val b = Button(this).apply {
                    text = lvl.toString()
                    textSize = 26f
                    typeface = Crayon.font
                    isAllCaps = false
                    setTextColor(Crayon.INK)
                    stateListAnimator = null
                    rotation = (((card.ordinal * 3 + lvl) % 3) - 1) * 1.4f
                    setOnClickListener { select(Choice(card, lvl)) }
                }
                cardButtons[card.ordinal][lvl - 1] = b
                row.addView(b, LinearLayout.LayoutParams(0, dp(58), 1f).apply {
                    setMargins(dp(3), dp(2), dp(3), dp(2))
                })
            }
            root.addView(row, LinearLayout.LayoutParams(match, wrap))
        }

        action = Button(this).apply {
            textSize = 26f
            typeface = Crayon.font
            isAllCaps = false
            setTextColor(Crayon.INK)
            stateListAnimator = null
            rotation = -1f
            setOnClickListener { onAction() }
        }
        root.addView(action, LinearLayout.LayoutParams(match, dp(66)).apply {
            topMargin = dp(8); marginStart = dp(18); marginEnd = dp(18)
        })

        chrome = Chrome(this, root)
        setContentView(chrome.root)
    }

    private fun hearts(hp: Int): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        for (i in 1..MAX_HP) {
            val start = sb.length
            sb.append("♥")
            sb.setSpan(
                ForegroundColorSpan(if (i <= hp) 0xFFE53935.toInt() else 0x33000000),
                start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        return sb
    }

    private fun info(name: String, i: Int): SpannableStringBuilder {
        val p = game.players[i]
        val sb = SpannableStringBuilder("$name\n")
        sb.append(hearts(p.hp))
        sb.append("  ${maxOf(p.hp, 0)}/$MAX_HP")
        if (p.bonus > 0) sb.append("\nnext attack +${p.bonus}!")
        return sb
    }

    private fun updateUi() {
        status.text = when (phase) {
            Phase.CONNECTING -> "Waiting for the other phone..."
            Phase.CHOOSING -> "Turn $turn: pick a card and level"
            Phase.LOCKED -> "Locked in! Waiting for ${opp.lowercase()}..."
            Phase.REVEALED -> "Round result"
            Phase.OVER -> "Game over"
        }
        val live = phase != Phase.CONNECTING
        oppInfo.visibility = if (live) View.VISIBLE else View.INVISIBLE
        myInfo.visibility = if (live) View.VISIBLE else View.INVISIBLE
        if (live) {
            oppInfo.text = info(opp, 1 - me)
            myInfo.text = info("You", me)
        }

        val shown = if (phase == Phase.LOCKED) locked else selected
        center.text = when (phase) {
            Phase.CONNECTING ->
                if (RelayConfig.enabled) "Both phones: open CardFight"
                else "Both phones: join the hotspot\nand open CardFight"
            Phase.CHOOSING -> shown?.let { "Selected:\n${it.card.label} ${it.level}" } ?: "Pick your move!"
            Phase.LOCKED -> shown?.let { "Locked:\n${it.card.label} ${it.level}" } ?: ""
            Phase.REVEALED, Phase.OVER -> lastReveal
        }

        for (card in Card.values()) for (lvl in 1..3) {
            val b = cardButtons[card.ordinal][lvl - 1] ?: continue
            val used = live && game.players[me].isUsed(card, lvl)
            val isShown = shown?.card == card && shown.level == lvl
            b.isEnabled = phase == Phase.CHOOSING && !used
            b.alpha = if (used) 0.3f else 1f
            b.background = CrayonDrawable(
                d,
                if (isShown) Crayon.YELLOW else Crayon.cardColor(card),
                seed = (card.ordinal * 7 + lvl).toLong(),
                thickDp = if (isShown) 4.5f else 3f,
                hatch = !used
            )
        }

        if (phase == Phase.CONNECTING) {
            action.visibility = View.INVISIBLE
        } else {
            action.visibility = View.VISIBLE
            val (label, color) = when (phase) {
                Phase.CHOOSING -> "LOCK IN!" to Crayon.ORANGE
                Phase.LOCKED -> "Waiting..." to Crayon.GREY
                Phase.REVEALED -> "NEXT TURN" to Crayon.BLUE
                else -> "NEW GAME" to Crayon.GREEN
            }
            action.text = label
            action.isEnabled = when (phase) {
                Phase.CHOOSING -> selected != null
                Phase.LOCKED -> false
                else -> true
            }
            action.alpha = if (action.isEnabled) 1f else 0.5f
            action.background = CrayonDrawable(d, color, seed = 41L, thickDp = 4f, radiusDp = 20f)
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

    private fun sendChoice(t: Int, c: Choice) = Link.send(T_DUEL, t, c.card.ordinal, c.level)

    private fun lockIn() {
        val c = selected ?: return
        locked = c
        phase = Phase.LOCKED
        if (solo) pending[turn] = DuelAi.choose(game, 1, Solo.difficulty(this))
        else if (me == 1) sendChoice(turn, c)      // the joined phone sends right away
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

    override fun onLink(host: Boolean) {
        if (!started) {
            started = true
            me = if (host) 0 else 1
            phase = Phase.CHOOSING
        } else if (me == 1 && phase == Phase.LOCKED) {
            locked?.let { sendChoice(turn, it) }  // connection blipped: resend our pick
        }
        updateUi()
    }

    override fun onMessage(m: IntArray, from: Int) {
        if (Link.isHost && from != 1) return      // Card Duel is two phones only
        when (m[0]) {
            T_DUEL -> if (m.size >= 4 && m[2] in 0..2 && m[3] in 1..3) {
                onOpponent(m[1], Choice(Card.values()[m[2]], m[3]))
            }
            T_PICK -> if (m.size >= 2) {
                if (m[1] == GAME_MEMORY) {
                    Link.detach(this)
                    startActivity(Intent(this, MemoryActivity::class.java))
                    finish()
                } else if (started) {
                    newGame()                      // host started a fresh duel
                }
            }
        }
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
        if (me == 0 && !solo) sendChoice(turn, mine)   // host reveals its pick only now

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
        sb.append("You: ${desc(me)}\n$opp: ${desc(o)}\n\n")
        sb.append(line("You", me)).append(line(opp, o))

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

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        StarTap.onTouch(this, ev)               // hidden star gesture: sees every tap, never consumes it
        return super.dispatchTouchEvent(ev)
    }
}

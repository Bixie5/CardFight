package com.dcimdrop

import android.content.Context
import java.util.Random

/** Single-player settings and the computer opponents. No Android UI in here. */
object Solo {
    const val EXTRA = "solo"

    private val NAMES = arrayOf("Easy", "Normal", "Hard")

    fun difficulty(ctx: Context): Int =
        ctx.getSharedPreferences("cardfight", Context.MODE_PRIVATE).getInt("difficulty", 1).coerceIn(0, 2)

    fun cycle(ctx: Context): Int {
        val next = (difficulty(ctx) + 1) % 3
        ctx.getSharedPreferences("cardfight", Context.MODE_PRIVATE).edit().putInt("difficulty", next).apply()
        return next
    }

    fun label(d: Int): String = NAMES[d.coerceIn(0, 2)]

    /** Chance that the computer uses a card pair it has seen before in Memory Match. */
    fun memorySkill(d: Int): Double = doubleArrayOf(0.4, 0.75, 0.97)[d.coerceIn(0, 2)]
}

/** Card Duel computer: tries every move against every reply you could still make. */
object DuelAi {
    private val rnd = Random()

    private fun options(p: Player): List<Choice> {
        val list = ArrayList<Choice>()
        for (card in Card.values()) for (lvl in 1..3) if (!p.isUsed(card, lvl)) list.add(Choice(card, lvl))
        return list
    }

    private fun value(g: Game, me: Int): Double {
        when (g.result()) {
            me -> return 100.0
            2 -> return 0.0
            -1 -> {}
            else -> return -100.0
        }
        val a = g.players[me]
        val b = g.players[1 - me]
        return (a.hp - b.hp) + 0.4 * (a.bonus - b.bonus)
    }

    fun choose(g: Game, me: Int, diff: Int): Choice {
        val mine = options(g.players[me])
        val theirs = options(g.players[1 - me])
        if (mine.size == 1 || theirs.isEmpty()) return mine[0]
        if (diff == 0 && rnd.nextDouble() < 0.5) return mine[rnd.nextInt(mine.size)]

        val noise = when (diff) { 0 -> 1.5; 1 -> 0.8; else -> 0.3 }
        var best = mine[0]
        var bestScore = Double.NEGATIVE_INFINITY
        for (m in mine) {
            var sum = 0.0
            var worst = Double.MAX_VALUE
            for (t in theirs) {
                val sim = g.copy()
                if (me == 0) sim.resolve(m, t) else sim.resolve(t, m)
                val s = value(sim, me)
                sum += s
                if (s < worst) worst = s
            }
            val avg = sum / theirs.size
            val score = (if (diff == 2) 0.6 * avg + 0.4 * worst else avg) + rnd.nextDouble() * noise
            if (score > bestScore) {
                bestScore = score
                best = m
            }
        }
        return best
    }
}

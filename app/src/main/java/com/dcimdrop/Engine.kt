package com.dcimdrop

/** Pure game rules, no Android dependencies. */

const val MAX_HP = 10

enum class Card(val label: String) { ATTACK("Attack"), DEFEND("Defend"), HEAL("Heal") }

data class Choice(val card: Card, val level: Int)

class Player {
    var hp = MAX_HP
    var bonus = 0                       // added to the next attack played
    private val used = Array(3) { BooleanArray(3) }

    fun isUsed(card: Card, level: Int) = used[card.ordinal][level - 1]

    fun copyFrom(o: Player) {
        hp = o.hp
        bonus = o.bonus
        for (i in 0..2) for (j in 0..2) used[i][j] = o.used[i][j]
    }

    /** Using the last remaining level of a card refreshes all three levels of that card. */
    fun markUsed(card: Card, level: Int) {
        val row = used[card.ordinal]
        row[level - 1] = true
        if (row.all { it }) row.fill(false)
    }
}

class Outcome(
    val atk: IntArray,        // effective attack value per player (0 if not attacking)
    val dHp: IntArray,        // actual HP change per player
    val bonusGain: IntArray   // bonus gained for next attack per player
)

class Game {
    val players = arrayOf(Player(), Player())

    fun copy(): Game {
        val g = Game()
        for (i in 0..1) g.players[i].copyFrom(players[i])
        return g
    }

    /** -1 = ongoing, 0 / 1 = that player won, 2 = draw. */
    fun result(): Int {
        val a = players[0].hp <= 0
        val b = players[1].hp <= 0
        return when {
            a && b -> 2
            a -> 1
            b -> 0
            else -> -1
        }
    }

    fun resolve(c0: Choice, c1: Choice): Outcome {
        val c = arrayOf(c0, c1)
        val p = players
        val before = intArrayOf(p[0].hp, p[1].hp)
        val atk = IntArray(2) { if (c[it].card == Card.ATTACK) c[it].level + p[it].bonus else 0 }
        val dmg = IntArray(2)
        val heal = IntArray(2)
        val gain = IntArray(2)

        for (i in 0..1) {
            val o = 1 - i
            val mine = c[i]
            val theirs = c[o]
            when (mine.card) {
                Card.ATTACK -> when (theirs.card) {
                    Card.ATTACK -> dmg[o] += atk[i]
                    Card.DEFEND -> {
                        val d = theirs.level
                        if (atk[i] > d) dmg[o] += atk[i] - d
                        else if (atk[i] < d) dmg[i] += d - atk[i]
                    }
                    Card.HEAL -> dmg[o] += atk[i] + theirs.level
                }
                Card.DEFEND -> if (theirs.card != Card.ATTACK) gain[i] += mine.level
                Card.HEAL -> if (theirs.card != Card.ATTACK) heal[i] += mine.level
            }
        }

        for (i in 0..1) {
            if (c[i].card == Card.ATTACK) p[i].bonus = 0
            p[i].bonus += gain[i]
            p[i].hp = minOf(MAX_HP, p[i].hp - dmg[i] + heal[i])
            p[i].markUsed(c[i].card, c[i].level)
        }
        return Outcome(atk, intArrayOf(p[0].hp - before[0], p[1].hp - before[1]), gain)
    }
}

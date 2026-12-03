package com.dcimdrop

import java.util.Collections
import java.util.Random

/** Pure Memory Match rules, no Android dependencies. Player 0 = hotspot host, 1 = guest. */

const val MEM_COLS = 4
const val MEM_ROWS = 7
const val MEM_CARDS = MEM_COLS * MEM_ROWS          // 28
const val MEM_PAIRS = MEM_CARDS / 2                // 14
const val MEM_SHUFFLE_EVERY = 4                    // turns; a turn = one player's two reveals
const val MEM_HEADER = 7

class MemoryGame(private val rnd: Random = Random()) {

    val symbol = IntArray(MEM_CARDS)                       // symbol (0..13) at each position
    val matched = BooleanArray(MEM_CARDS)
    val owner = IntArray(MEM_CARDS) { -1 }                 // who collected the pair
    val faceUp = BooleanArray(MEM_CARDS)                   // revealed this turn, not matched
    val score = IntArray(2)

    var current = 0
        private set
    var first = -1
        private set
    var second = -1
        private set
    var locked = false                                     // two cards shown, waiting for resolve()
        private set
    var lastMatch = false
        private set
    var bonus = false                                      // current player is on an extra turn
        private set
    var justShuffled = false
        private set
    var shuffles = 0
        private set
    var turnsSinceShuffle = 0
        private set

    init {
        val syms = MutableList(MEM_CARDS) { it / 2 }
        shuffleList(syms)
        for (i in 0 until MEM_CARDS) symbol[i] = syms[i]
    }

    val over: Boolean
        get() = score[0] + score[1] == MEM_PAIRS

    fun canFlip(player: Int, pos: Int): Boolean =
        !over && !locked && player == current && pos in 0 until MEM_CARDS &&
            !matched[pos] && !faceUp[pos]

    /** Reveal a card. Returns true if it was accepted. */
    fun flip(player: Int, pos: Int): Boolean {
        if (!canFlip(player, pos)) return false
        justShuffled = false
        bonus = false
        faceUp[pos] = true
        if (first < 0) {
            first = pos
            return true
        }
        second = pos
        locked = true
        lastMatch = symbol[first] == symbol[second]
        if (lastMatch) {
            matched[first] = true
            matched[second] = true
            faceUp[first] = false
            faceUp[second] = false
            owner[first] = player
            owner[second] = player
            score[player]++
        }
        return true
    }

    /**
     * Ends the turn after the two cards have been on show for a moment:
     * wrong cards go back face down in the same spot and the turn passes;
     * a match gives the same player another turn. Every 4th turn the
     * unmatched cards swap places.
     */
    fun resolve() {
        if (!locked) return
        faceUp[first] = false
        faceUp[second] = false
        first = -1
        second = -1
        locked = false
        turnsSinceShuffle++
        if (over) return
        if (lastMatch) bonus = true else current = 1 - current
        if (turnsSinceShuffle >= MEM_SHUFFLE_EVERY) {
            shuffleUnmatched()
            turnsSinceShuffle = 0
            shuffles++
            justShuffled = true
        }
    }

    private fun shuffleUnmatched() {
        val pos = (0 until MEM_CARDS).filter { !matched[it] }
        val syms = pos.map { symbol[it] }.toMutableList()
        val before = syms.toList()
        var tries = 0
        do {
            shuffleList(syms)
            tries++
        } while (syms == before && pos.size > 2 && tries < 30)
        for (i in pos.indices) symbol[pos[i]] = syms[i]
    }

    private fun <T> shuffleList(list: MutableList<T>) {
        for (i in list.size - 1 downTo 1) Collections.swap(list, i, rnd.nextInt(i + 1))
    }

    /**
     * What the other phone is told. Face-down cards are sent as 0, so the guest
     * never learns hidden symbols.
     * code = symbol + 16 * state (0 hidden, 1 face up, 2 matched) + 64 * owner
     */
    fun snapshot(): IntArray {
        val a = IntArray(MEM_HEADER + MEM_CARDS)
        a[0] = T_MEM_STATE
        a[1] = current
        a[2] = turnsSinceShuffle
        a[3] = score[0]
        a[4] = score[1]
        a[5] = (if (over) 1 else 0) or (if (locked) 2 else 0) or (if (lastMatch) 4 else 0) or
            (if (bonus) 8 else 0) or (if (justShuffled) 16 else 0)
        a[6] = shuffles
        for (i in 0 until MEM_CARDS) {
            a[MEM_HEADER + i] = when {
                matched[i] -> symbol[i] + 16 * 2 + 64 * owner[i]
                faceUp[i] -> symbol[i] + 16
                else -> 0
            }
        }
        return a
    }
}

/** Read-only view of a snapshot, used by both phones to draw the board. */
class MemView(private val a: IntArray) {
    val current: Int get() = a[1]
    val untilShuffle: Int get() = MEM_SHUFFLE_EVERY - a[2]
    val over: Boolean get() = (a[5] and 1) != 0
    val locked: Boolean get() = (a[5] and 2) != 0
    val lastMatch: Boolean get() = (a[5] and 4) != 0
    val bonus: Boolean get() = (a[5] and 8) != 0
    val justShuffled: Boolean get() = (a[5] and 16) != 0
    val shuffles: Int get() = a[6]
    fun score(p: Int): Int = a[3 + p]
    fun state(i: Int): Int = (a[MEM_HEADER + i] / 16) % 4      // 0 hidden, 1 face up, 2 matched
    fun sym(i: Int): Int = a[MEM_HEADER + i] % 16
    fun owner(i: Int): Int = a[MEM_HEADER + i] / 64
}

package com.dcimdrop

const val GAME_PORT = 8766

// Message types: the first int of every message sent between the two phones.
const val T_DUEL = 1        // turn, card, level
const val T_PICK = 2        // game id: the host chose a game
const val T_MEM_STATE = 3   // full Memory Match snapshot (host -> guest)
const val T_MEM_FLIP = 4    // card position (guest -> host)
const val T_MEM_AGAIN = 5   // guest asks the host for a fresh Memory Match
const val T_ARM = 6         // host started file transfer: the guest should arm too

// Game ids
const val GAME_DUEL = 1
const val GAME_MEMORY = 2

const val T_HELLO = 7       // host -> guest: your player number, how many phones are playing

const val MAX_PHONES = 4    // host + up to 3 guests (hotspot mode)

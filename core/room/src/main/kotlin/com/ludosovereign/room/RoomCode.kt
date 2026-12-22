package com.ludosovereign.room

import kotlin.random.Random

/** Room codes are lower-case, 3 to 24 characters: letters, digits, `-` and `_`. */
object RoomCode {
    const val MAX_LENGTH = 24
    private val VALID = Regex("[a-z0-9][a-z0-9_-]{2,23}")
    /** No 0/o, 1/l/i: easy to read out loud. */
    private const val ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"

    fun normalize(raw: String): String = raw.trim().lowercase(java.util.Locale.ROOT).replace(Regex("\\s+"), "-")
    fun isValid(code: String): Boolean = VALID.matches(code)
    fun random(random: Random): String = buildString { repeat(6) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }
}

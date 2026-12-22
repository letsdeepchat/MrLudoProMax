package com.ludosovereign.engine

/**
 * Which palette colour each board seat wears, clockwise from the top left. Classic board: red
 * top-left, green top-right, blue bottom-right, yellow bottom-left. Palette order: red, green,
 * yellow, blue, purple, orange.
 */
object SeatColors {
    private val BY_SEAT = intArrayOf(0, 1, 3, 2, 4, 5)
    fun colorOf(seat: Int): Int = BY_SEAT[seat.mod(BY_SEAT.size)]
    fun seatOf(color: Int): Int = BY_SEAT.indexOf(color).also { require(it >= 0) { "colour $color" } }
}

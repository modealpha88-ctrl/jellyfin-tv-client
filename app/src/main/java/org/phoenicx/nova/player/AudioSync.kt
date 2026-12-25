package org.phoenicx.nova.player

internal data class AudioSync(
    val ms: Int = 0,
    val stereo: Boolean = false,
    val pass: Boolean = true,
    val offload: Boolean = false,
    val software: Boolean = false,
) {
    val encoded get() = pass && !stereo && !software
    val useOffload get() = encoded && offload
    fun step(direction: Int) = copy(ms = (ms + direction * 50).coerceIn(-5000, 5000))
    fun reset() = copy(ms = 0)

    // Audio remains the clock. A negative value holds pictures back, leaving
    // the stream timestamps, seeks and reported watch position untouched.
    fun videoTime(positionUs: Long) = positionUs + ms * 1000L
}

package pl.szybkatv.core

/** Which OK presses on the selected type are only leftovers of changing it and must not open categories. */
object TypeKey {
    /** For this many milliseconds after a type change OK does nothing. */
    const val WINDOW = 600L

    fun ignore(repeat: Int, time: Long, changed: Long?) = repeat > 0 || changed != null && time - changed < WINDOW
}

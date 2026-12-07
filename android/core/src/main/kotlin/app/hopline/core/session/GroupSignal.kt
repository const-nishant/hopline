package app.hopline.core.session

/**
 * One-tap messages a rider can send to the whole group. [code] is the wire value and must never
 * change; a code this version does not know is ignored, so new signals can be added later.
 */
enum class GroupSignal(val code: Int, val phrase: String) {
    STOP(1, "stop"),
    FUEL(2, "fuel needed"),
    REGROUP(3, "regroup"),
    HAZARD(4, "hazard ahead"),
    SLOW_DOWN(5, "slow down"),
    ALL_GOOD(6, "all good"),
    ;

    companion object {
        fun fromCode(code: Int): GroupSignal? = entries.firstOrNull { it.code == code }
    }
}

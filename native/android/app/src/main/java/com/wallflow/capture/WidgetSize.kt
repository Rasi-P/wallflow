package com.wallflow.capture

internal enum class WidgetSize(val columns: Int) {
    SMALL(0), WIDE(0), MEDIUM(1), LARGE(2);

    fun slots(height: Float): Int = when (this) {
        SMALL, WIDE -> 0
        MEDIUM -> 2
        LARGE -> if (height >= 320) 8 else if (height >= 250) 6 else 4
    }

    companion object {
        fun fit(width: Float, height: Float): WidgetSize = when {
            width < 106 -> SMALL
            height < 112 -> WIDE
            width < 224 -> MEDIUM
            else -> LARGE
        }
    }
}

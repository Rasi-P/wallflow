package com.wallflow.capture

internal enum class WidgetSize(val columns: Int, val rows: Int) {
    COMPACT(0, 0), HORIZONTAL(2, 1), STANDARD(2, 2), WIDE(3, 2), LARGE(2, 4);

    fun rowCount(height: Float) = when {
        this == LARGE && height < 286f -> 3
        else -> rows
    }

    fun slots(height: Float) = columns * rowCount(height)

    companion object {
        fun fit(width: Float, height: Float): WidgetSize = when {
            width < 106f || height < 48f -> COMPACT
            height < 112f -> HORIZONTAL
            width >= 224f && height >= 220f -> LARGE
            width >= 250f -> WIDE
            else -> STANDARD
        }
    }
}

package com.jay.fxi.ui.rates

/**
 * How much the figure inside a rate bar shrinks to fit, as iOS's `minimumScaleFactor(0.8)` does (Polish r3).
 *
 * The shortest bar leaves the figure little room: on a 360dp phone at the app's 1.1× text, `1325.24` ran past it and the line
 * breaker cut the last digit off. The figure is measured before it is drawn, so no frame shows it cut, and shrinks no further
 * than [MIN_SCALE]; a figure still too wide there is a layout fault for the device tests to catch, not one to hide.
 */
object RateFigureFit {
    /** iOS `RateBarView`'s `minimumScaleFactor(0.8)`. */
    const val MIN_SCALE = 0.8f

    /** Measurements before the floor, including the natural width. */
    const val PASSES = 3

    /**
     * The scale, in `MIN_SCALE..1`, at which the figure fits [room]. [widthAt] gives the figure's width at a scale, in the same
     * unit as [room]. A width that is not larger than the room fits. A scale above the floor is returned only once it was
     * measured to fit. With positive room the floor is measured before it is returned, even if it still overflows.
     * With no room the floor is returned immediately.
     */
    fun scale(room: Float, widthAt: (Float) -> Float): Float {
        if (!(room > 0f)) return MIN_SCALE
        var scale = 1f
        var probesLeft = PASSES
        while (true) {
            val width = widthAt(scale)
            if (width <= room || scale == MIN_SCALE) return scale
            probesLeft--
            scale = if (probesLeft == 0) MIN_SCALE else maxOf(MIN_SCALE, scale * room / width)
        }
    }
}

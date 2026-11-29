package com.wallflow.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetSizeTest {
    @Test fun capacityUsesLauncherDimensions() {
        assertEquals(WidgetSize.SMALL, WidgetSize.fit(79f, 152f))
        assertEquals(WidgetSize.WIDE, WidgetSize.fit(155f, 73f))
        assertEquals(WidgetSize.MEDIUM, WidgetSize.fit(148f, 154f))
        assertEquals(WidgetSize.LARGE, WidgetSize.fit(294f, 154f))
        assertEquals(4, WidgetSize.LARGE.slots(154f))
        assertEquals(6, WidgetSize.LARGE.slots(265f))
        assertEquals(8, WidgetSize.LARGE.slots(341f))
    }
}

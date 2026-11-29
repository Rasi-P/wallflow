package com.wallflow.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetSizeTest {
    @Test fun capacityUsesLauncherDimensions() {
        assertEquals(WidgetSize.COMPACT, WidgetSize.fit(79f, 152f))
        assertEquals(WidgetSize.HORIZONTAL, WidgetSize.fit(155f, 73f))
        assertEquals(WidgetSize.STANDARD, WidgetSize.fit(148f, 154f))
        assertEquals(WidgetSize.WIDE, WidgetSize.fit(294f, 154f))
        assertEquals(WidgetSize.LARGE, WidgetSize.fit(294f, 335f))
        assertEquals(4, WidgetSize.STANDARD.slots(154f))
        assertEquals(6, WidgetSize.WIDE.slots(154f))
        assertEquals(6, WidgetSize.LARGE.slots(265f))
        assertEquals(8, WidgetSize.LARGE.slots(341f))
    }
}

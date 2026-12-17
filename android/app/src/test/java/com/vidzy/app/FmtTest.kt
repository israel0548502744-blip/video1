package com.vidzy.app

import com.vidzy.app.ui.Fmt
import org.junit.Assert.assertEquals
import org.junit.Test

class FmtTest {
    // apk-3 crashed on the benchmark screen: "...% · %.0f°".format() read "% ·" as a format spec.
    @Test fun batteryChip() {
        assertEquals("סוללה 42% · 37°", Fmt.battery(42, 36.6f, false))
        assertEquals("סוללה 100% · 40° · בטעינה", Fmt.battery(100, 40.2f, true))
    }
}

package com.localmind.app.agent

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import android.app.Application

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PhoneTextTest {
    @Test
    fun `the screen becomes a short list`() {
        val dump = """<?xml version='1.0' encoding='UTF-8'?><hierarchy rotation="0">
            <node package="com.android.settings" text="" class="android.widget.FrameLayout" clickable="false" content-desc="" bounds="[0,0][100,200]">
            <node text="Wi-Fi &amp; more" class="android.widget.TextView" clickable="true" content-desc="" bounds="[0,10][100,30]"/>
            <node text="" class="android.widget.Switch" checkable="true" checked="true" clickable="true" content-desc="Bluetooth" bounds="[80,40][100,60]"/>
            <node text="" class="android.widget.EditText" clickable="true" content-desc="" bounds="[0,60][100,80]"/>
            <node text="hidden" class="android.widget.TextView" clickable="false" content-desc="" bounds="[0,0][0,0]"/></node></hierarchy>"""
        assertEquals(
            "App on the screen: com.android.settings\n(50,20) button: Wi-Fi & more\n(90,50) switch, on: Bluetooth\n(50,70) field: ",
            screenText(dump),
        )
    }

    @Test
    fun `text for the shell stays one word`() = assertEquals("'it'\\''s; rm -rf \$HOME'", quoted("it's; rm -rf \$HOME"))

    @Test
    fun `pages are reduced to their text`() = assertEquals(
        "A & B\n\nHello world\nSecond",
        pageText("<html><head><title>A &amp; B</title><style>x{}</style></head><body><script>var a = '<p>no</p>';</script><nav>Menu</nav><h1>Hello   <b>world</b></h1>\n<!-- c --><p>Second</p></body></html>"),
    )
}

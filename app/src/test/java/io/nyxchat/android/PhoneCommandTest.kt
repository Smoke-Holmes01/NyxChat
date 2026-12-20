package io.nyxchat.android

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PhoneCommandTest {
    @Test fun invalidOrSensitiveOperationsFailBeforeApproval() {
        fun invalid(action: PhoneTool, args: String) {
            assertThrows(Problem::class.java) { action.command(Json.parseToJsonElement(args).jsonObject) }
        }
        invalid(PhoneTool.OPEN, """{"package":"a"}""")
        invalid(PhoneTool.READ, """{"all":true}""")
        invalid(PhoneTool.SCROLL, """{"node":1,"direction":"any"}""")
        invalid(PhoneTool.SWIPE, """{"direction":"forward"}""")
        invalid(PhoneTool.TAP, """{"node":0}""")
        invalid(PhoneTool.HOLD, """{"node":"1"}""")
        invalid(PhoneTool.TYPE, """{"node":1,"text":"验证码 123456"}""")
        invalid(PhoneTool.TYPE, """{"node":1,"text":"submit\nnow"}""")
        assertTrue(privateField.containsMatchIn("Enter Password"))
        assertEquals("hello", PhoneTool.TYPE.command(buildJsonObject {
            put("node", 1)
            put("text", "hello")
        }).text)
    }

    @Test fun imageFollowupIsAnImageForEachSupportedProtocol() {
        for (protocol in Protocol.entries) {
            val p = Provider().switchTo(protocol).withTestProject()
            val image = p.windowImage("test", byteArrayOf(0, 1, 2, 3))
            assertEquals(USER, image.string("role"))
            assertTrue("AAECAw==" in image.toString())
        }
    }
}

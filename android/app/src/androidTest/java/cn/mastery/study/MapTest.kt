package cn.mastery.study

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test

class MapTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    @Test fun rendering() {
        val tree = outlineTree("Guide.txt",listOf(JSONObject().put("chapter","Chapter 2").put("title","effect 永远是名词")))
        ui.runOnUiThread { ui.activity.setContent { MapView(tree) {} } }
        ui.waitUntil(9500) { ui.onAllNodesWithText("导图就绪",substring=true).fetchSemanticsNodes().isNotEmpty() }
    }
}

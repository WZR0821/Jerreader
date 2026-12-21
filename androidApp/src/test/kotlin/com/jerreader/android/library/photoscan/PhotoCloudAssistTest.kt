package com.jerreader.android.library.photoscan

import com.jerreader.android.translation.AIAPIStyle
import com.jerreader.android.translation.AIProviderKind
import com.jerreader.android.translation.DirectAIConfiguration
import com.jerreader.shared.scan.Pt
import com.jerreader.shared.scan.Quad
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 云端看图辅助 (2.10.0 R5, design §4). Only a Mock transport: no network, no key.
 * What the model says is checked on the device, and a failure says nothing.
 */
class PhotoCloudAssistTest {
    private val identity: (Pt) -> Pt = { it }

    private fun answer(vararg corners: Double) = PhotoCloudAssistAnswer(
        listOf(Pt(corners[0], corners[1]), Pt(corners[2], corners[3]), Pt(corners[4], corners[5]), Pt(corners[6], corners[7]))
    )

    private fun configuration(kind: AIProviderKind = AIProviderKind.DEEPSEEK, style: AIAPIStyle = AIAPIStyle.CHAT_COMPLETIONS) =
        DirectAIConfiguration(
            kind = kind,
            displayName = kind.title,
            endpoint = "https://example.test/v1/chat/completions",
            model = "vision-test",
            apiKey = "test-key",
            style = style,
            reasoning = null
        )

    private fun chatAnswer(text: String) = JSONObject()
        .put("choices", org.json.JSONArray().put(JSONObject().put("message", JSONObject().put("content", text))))
        .toString()

    private val goodAnswer = """```json
{"rotation":0,"corners":{"tl":[50,40],"tr":[950,60],"br":[930,980],"bl":[70,1000]},"spread":false}
```"""

    @Test fun explicitlyTaggedCoordinatesAreMappedBeforeGeometryChecks() {
        val ranges = listOf(
            """{"unit":"0-1000","corners":{"tl":[100,100],"tr":[900,100],"br":[900,900],"bl":[100,900]}}""",
            """{"coordinate_space":"0-1","corners":{"tl":[0.1,0.1],"tr":[0.9,0.1],"br":[0.9,0.9],"bl":[0.1,0.9]}}"""
        )
        for (text in ranges) {
            val answer = checkNotNull(PhotoCloudAssistProtocol.parse(text, 800, 600))
            assertEquals(listOf(Pt(80.0,60.0), Pt(720.0,60.0), Pt(720.0,540.0), Pt(80.0,540.0)), answer.corners)
            assertNotNull(PhotoCloudAssistProtocol.accept(answer, 800, 600) { it })
            assertNull(PhotoCloudAssistProtocol.parse(text, 0, 600))
        }
        for (tag in listOf("\"rotation\":false", "\"coordinate_space\":\"px\"", "\"width\":400", "\"rotation\":90")) {
            assertNull(PhotoCloudAssistProtocol.parse(ranges.first().replace("\"corners\"", "$tag,\"corners\""), 800, 600))
        }
    }

    @Test
    fun theReplyIsReadFromFencedOrPlainJson() {
        val parsed = PhotoCloudAssistProtocol.parse(goodAnswer)
        assertNotNull(parsed)
        assertEquals(listOf(Pt(50.0, 40.0), Pt(950.0, 60.0), Pt(930.0, 980.0), Pt(70.0, 1000.0)), parsed!!.corners)
        assertNotNull(PhotoCloudAssistProtocol.parse("好的：{\"corners\":{\"tl\":[0,0],\"tr\":[1,0],\"br\":[1,1],\"bl\":[0,1]}} 完"))
        assertNull(PhotoCloudAssistProtocol.parse("无法判断"))
        assertNull(PhotoCloudAssistProtocol.parse(goodAnswer.replace("[50,40]", "[true,40]")))
        assertNull(PhotoCloudAssistProtocol.parse(goodAnswer.replace("rotation\":0", "rotation\":90")))
        assertNull(PhotoCloudAssistProtocol.parse(goodAnswer.replace("rotation\":0", "unit\":\"normalized\"")))
        assertNull(PhotoCloudAssistProtocol.accept(parsed, 1000, 1000) { Pt(Double.NaN, 5.0) })
        assertNull(PhotoCloudAssistProtocol.parse("""{"corners":{"tl":[0,0],"tr":[1,0],"br":[1,1]}}"""))
        assertNull(PhotoCloudAssistProtocol.parse("""{"corners":{"tl":[0,0],"tr":[1,0],"br":[1,1],"bl":["a",1]}}"""))
        assertNull(PhotoCloudAssistProtocol.parse("""{"rotation":1}"""))
    }

    @Test
    fun theFrameMustBeConvexLargeEnoughAndInsideThePicture() {
        // 1000 × 1000 picture.
        val good = answer(50.0, 40.0, 950.0, 60.0, 930.0, 980.0, 70.0, 1000.0)
        assertNotNull(PhotoCloudAssistProtocol.accept(good, 1000, 1000, identity))

        // Less than 10% of the picture.
        assertNull(PhotoCloudAssistProtocol.accept(answer(100.0, 100.0, 300.0, 100.0, 300.0, 300.0, 100.0, 300.0), 1000, 1000, identity))
        // A corner inside the triangle the other three make: not convex.
        assertNull(PhotoCloudAssistProtocol.accept(answer(0.0, 0.0, 900.0, 0.0, 900.0, 900.0, 800.0, 100.0), 1000, 1000, identity))
        // 2% outside is allowed (and brought back inside); more is not.
        val slightlyOut = PhotoCloudAssistProtocol.accept(answer(-15.0, -15.0, 1015.0, -15.0, 1015.0, 1015.0, -15.0, 1015.0), 1000, 1000, identity)
        assertNotNull(slightlyOut)
        slightlyOut!!.corners.forEach { assertTrue(it.x in 0.0..1000.0 && it.y in 0.0..1000.0) }
        assertNull(PhotoCloudAssistProtocol.accept(answer(-30.0, 0.0, 1000.0, 0.0, 1000.0, 1000.0, 0.0, 1000.0), 1000, 1000, identity))
        assertNull(PhotoCloudAssistProtocol.accept(answer(0.0, 0.0, 1000.0, 0.0, 1000.0, 1021.0, 0.0, 1000.0), 1000, 1000, identity))
    }

    @Test
    fun theFrameComesBackInPhotoCoordinatesInTheOrderTheModelGaveIt() {
        // The small picture is the photo at 1/4 scale: photo = 4 × small. tl, tr, br, bl clockwise, as iOS demands.
        val quad = PhotoCloudAssistProtocol.accept(
            answer(20.0, 20.0, 200.0, 20.0, 200.0, 180.0, 20.0, 180.0),
            width = 250, height = 200
        ) { Pt(it.x * 4, it.y * 4) }
        assertNotNull(quad)
        assertEquals(Quad(Pt(80.0, 80.0), Pt(800.0, 80.0), Pt(800.0, 720.0), Pt(80.0, 720.0)), quad)
    }

    @Test
    fun aFrameThatIsNotClockwiseIsDroppedNotReordered() {
        // iOS drops it; the Android check used to put the corners in order first and accept it.
        val counterClockwise = answer(20.0, 20.0, 20.0, 180.0, 200.0, 180.0, 200.0, 20.0)
        assertNull(PhotoCloudAssistProtocol.accept(counterClockwise, 250, 200, identity))
        // Self-crossing (a bow tie): no turn order makes it a frame. A clockwise frame whose labels are only
        // rotated by one corner is still clockwise and is accepted on both sides, so it is not used here.
        val shuffled = answer(20.0, 20.0, 200.0, 180.0, 200.0, 20.0, 20.0, 180.0)
        assertNull(PhotoCloudAssistProtocol.accept(shuffled, 250, 200, identity))
    }

    @Test
    fun thePromptAsksOnlyForTheCornersOfAnUprightPicture() {
        val system = PhotoCloudAssistProtocol.SYSTEM_PROMPT
        val question = PhotoCloudAssistProtocol.prompt(640, 480)
        assertTrue(system.startsWith("你是文档扫描助手。图里是一张用手机拍的书页照片，已经摆正"))
        assertTrue(system.endsWith("""{"unit":"px","corners":{"tl":[x,y],"tr":[x,y],"br":[x,y],"bl":[x,y]}}"""))
        assertTrue(question.startsWith("这张图宽 640、高 480 像素"))
        for (text in listOf(system, question)) {
            assertFalse(text.contains("rotation"))
            assertFalse(text.contains("spread"))
            assertFalse(text.contains("转几次"))
        }
    }

    @Test
    fun deepSeekAndDoubaoThinkingIsSwitchedOffAndOtherModelsAreLeftAlone() {
        val body = """{"model":"m","messages":[]}"""
        for (kind in listOf(AIProviderKind.DEEPSEEK, AIProviderKind.DOUBAO)) {
            val changed = JSONObject(PhotoCloudAssistService.withoutThinking(configuration(kind), body))
            assertEquals("disabled", changed.getJSONObject("thinking").getString("type"))
        }
        assertEquals(body, PhotoCloudAssistService.withoutThinking(configuration(AIProviderKind.OPENAI), body))
        assertEquals(body, PhotoCloudAssistService.withoutThinking(configuration(AIProviderKind.QWEN), body))
        assertEquals(body, PhotoCloudAssistService.withoutThinking(configuration(AIProviderKind.DEEPSEEK, AIAPIStyle.RESPONSES), body))
    }

    @Test
    fun aServiceThatCannotSendPicturesSendsNothing() {
        assertTrue(PhotoCloudAssistService.canSend(configuration()))
        assertFalse(PhotoCloudAssistService.canSend(configuration().copy(apiKey = "")))
        assertFalse(PhotoCloudAssistService.canSend(configuration().copy(endpoint = "http://example.test/v1")))
        assertFalse(PhotoCloudAssistService.canSend(configuration(AIProviderKind.CHATGPT_PLAN)))
    }

    @Test
    fun aGoodReplyBecomesASuggestion() = runBlocking {
        var posts = 0
        var sentBody = ""
        val service = PhotoCloudAssistService(configuration(), { _, _, body ->
            posts += 1
            sentBody = body
            200 to chatAnswer(goodAnswer)
        })
        val quad = service.suggest(PhotoCloudAssistImage(byteArrayOf(1, 2, 3), 1000, 1000) { Pt(it.x * 2, it.y * 2) })
        assertEquals(1, posts)
        assertEquals("disabled", JSONObject(sentBody).getJSONObject("thinking").getString("type"))
        assertNotNull(quad)
        assertEquals(Pt(100.0, 80.0), quad!!.tl)
        assertEquals(Pt(140.0, 2000.0), quad.bl)
    }

    @Test
    fun everyKindOfFailureIsSilent() = runBlocking {
        val image = PhotoCloudAssistImage(byteArrayOf(1), 1000, 1000) { it }
        // The service refuses, answers nonsense, or gives a frame that does not check out; the transport throws.
        assertNull(PhotoCloudAssistService(configuration(), { _, _, _ -> 500 to "" }).suggest(image))
        assertNull(PhotoCloudAssistService(configuration(), { _, _, _ -> 200 to chatAnswer("看不清") }).suggest(image))
        assertNull(PhotoCloudAssistService(configuration(), { _, _, _ -> 200 to "not json" }).suggest(image))
        val tiny = """{"corners":{"tl":[10,10],"tr":[60,10],"br":[60,60],"bl":[10,60]}}"""
        assertNull(PhotoCloudAssistService(configuration(), { _, _, _ -> 200 to chatAnswer(tiny) }).suggest(image))
        assertNull(PhotoCloudAssistService(configuration(), { _, _, _ -> throw java.io.IOException("offline") }).suggest(image))
        var posts = 0
        val cannot = PhotoCloudAssistService(configuration().copy(apiKey = ""), { _, _, _ -> posts += 1; 200 to "" })
        assertNull(cannot.suggest(image))
        assertEquals(0, posts)
    }

    @Test
    fun theRunnerAsksOnePageAtATimeAndStopsWhenSwitchedOff() = runBlocking {
        var inFlight = 0
        var most = 0
        val service = PhotoCloudAssistService(configuration(), { _, _, _ ->
            inFlight += 1
            most = maxOf(most, inFlight)
            inFlight -= 1
            200 to chatAnswer(goodAnswer)
        })
        var enabled = true
        val found = mutableListOf<String>()
        val prepared = mutableListOf<String>()
        fun request(key: String) = PhotoCloudAssistRequest(key) {
            prepared += key
            if (key == "gone") null else PhotoCloudAssistImage(byteArrayOf(1), 1000, 1000) { it }
        }
        PhotoCloudAssistRunner(service) { enabled }.run(listOf(request("a"), request("gone"), request("b"), request("c"))) { key, _ ->
            found += key
            if (key == "b") enabled = false
        }
        assertEquals(listOf("a", "b"), found)
        // The photo that is gone is skipped; after the switch went off, nothing more is prepared.
        assertEquals(listOf("a", "gone", "b"), prepared)
        assertEquals(1, most)
    }
}

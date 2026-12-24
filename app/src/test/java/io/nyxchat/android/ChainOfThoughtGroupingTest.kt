package io.nyxchat.android

import org.junit.Assert.*
import org.junit.Test

class ChainOfThoughtGroupingTest {
    @Test fun legacyTraceGroupsReasoningAndToolsBeforeFinalProse() {
        val steps = listOf(
            ToolStep(name = "nyx_time", title = "日期与时间", input = "{}", status = "已完成", output = "09:30"),
            ToolStep(name = "nyx_calculate", title = "JavaScript 计算", input = """{"expression":"6*7"}""", status = "执行中"),
        )
        val msg = Message(
            chat = "c1",
            seq = 1,
            role = BOT,
            status = RUNNING,
            thought = "先检查时间再做计算",
            body = "最终答复",
        )
        val blocks = groupMessageBlocks(msg, steps, emptyList(), receiving = true)
        assertEquals(2, blocks.size)

        val thinking = blocks[0] as MessageBlock.Thinking
        assertEquals(4, thinking.steps.size)
        assertTrue(thinking.steps[0] is CotStep.Reasoning)
        assertEquals("nyx_time", (thinking.steps[1] as CotStep.Tool).step.name)
        assertEquals("nyx_calculate", (thinking.steps[2] as CotStep.Tool).step.name)
        assertTrue(thinking.steps[3] is CotStep.ReceivingArgs)

        val prose = blocks[1] as MessageBlock.Prose
        assertEquals("最终答复", prose.text)
        assertTrue(prose.isTrailingStream)
    }

    @Test fun multiRoundOffsetsInterleaveThinkingAndProseChronologically() {
        val round1Prose = "第一阶段说明"
        val fullBody = "$round1Prose\n\n第二阶段结论"
        val steps = listOf(
            ToolStep(
                name = "nyx_time",
                title = "日期与时间",
                input = "{}",
                status = "已完成",
                output = "10:00",
                textOffset = 0,
                thoughtSegment = "思考第一轮",
                thoughtDurationMs = 1200L,
            ),
            ToolStep(
                name = "nyx_skill_nyx_chat_guide",
                title = "操作手册",
                input = "{}",
                status = "已完成",
                output = "手册内容",
                textOffset = round1Prose.length,
                thoughtSegment = "思考第二轮",
                thoughtDurationMs = 800L,
            ),
        )
        val msg = Message(
            chat = "c1",
            seq = 2,
            role = BOT,
            status = COMPLETE,
            thought = "思考第一轮\n思考第二轮\n收尾核对",
            body = fullBody,
        )

        val blocks = groupMessageBlocks(msg, steps, emptyList(), receiving = false)
        assertEquals(4, blocks.size)

        val firstCot = blocks[0] as MessageBlock.Thinking
        assertEquals(2, firstCot.steps.size)
        assertEquals("思考第一轮", (firstCot.steps[0] as CotStep.Reasoning).text)
        assertEquals("nyx_time", (firstCot.steps[1] as CotStep.Tool).step.name)

        assertEquals("第一阶段说明", (blocks[1] as MessageBlock.Prose).text)

        val secondCot = blocks[2] as MessageBlock.Thinking
        assertEquals(3, secondCot.steps.size)
        assertEquals("思考第二轮", (secondCot.steps[0] as CotStep.Reasoning).text)
        assertEquals("nyx_skill_nyx_chat_guide", (secondCot.steps[1] as CotStep.Tool).step.name)
        assertEquals("收尾核对", (secondCot.steps[2] as CotStep.Reasoning).text)

        assertEquals("第二阶段结论", (blocks[3] as MessageBlock.Prose).text)
    }

    @Test fun completedChartAndGeneratedImagesBreakOutOfThinking() {
        val chartInput = """{"title":"月度趋势","kind":"line","x":[1,2,3],"y":[10,20,15]}"""
        val steps = listOf(
            ToolStep(name = "nyx_time", title = "日期与时间", input = "{}", status = "已完成", output = "12:00"),
            ToolStep(name = LocalTool.CHART.id, title = "数据图表", input = chartInput, status = "已完成", output = "已显示图表"),
        )
        val images = listOf(NumberedImage(number = 1, file = "img-1.png", message = "m3", seq = 3L, generated = true))
        val msg = Message(chat = "c1", seq = 3, role = BOT, status = COMPLETE, body = "图表如上")

        val blocks = groupMessageBlocks(msg, steps, images, receiving = false)
        assertEquals(4, blocks.size)
        assertTrue(blocks[0] is MessageBlock.Thinking)
        assertEquals("月度趋势", (blocks[1] as MessageBlock.Chart).data.title)
        assertEquals("图表如上", (blocks[2] as MessageBlock.Prose).text)
        assertEquals(1, (blocks[3] as MessageBlock.GeneratedImages).images.size)
    }

    @Test fun thinkingTitleExtractorAndInterruptedStatusWork() {
        assertEquals("核对生图配置", "先读取上下文\n**核对生图配置**\n".extractThinkingTitle())
        assertEquals("检查服务商协议", "### 检查服务商协议".extractThinkingTitle())
        assertNull("普通思考段落没有标题".extractThinkingTitle())

        val runningStep = ToolStep("nyx_time", "日期与时间", "{}", "执行中")
        assertEquals("执行中", runningStep.effectiveStatus(messageRunning = true))
        assertEquals("已中断", runningStep.effectiveStatus(messageRunning = false))
    }
}

package com.skyfall.android.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CommandGrammarTest {

    @Test
    fun parsesAllSupportedCommands() {
        assertEquals(SkyfallCommand.TapIndex(3), LineParser.parseLine("tap #3"))
        assertEquals(SkyfallCommand.TapIndex(7), LineParser.parseLine("click #7"))
        assertEquals(SkyfallCommand.TapCoord(500, 300), LineParser.parseLine("tap 500 300"))
        assertEquals(
            SkyfallCommand.TypeText(3, "hello \"world\""),
            LineParser.parseLine("type #3 \"hello \\\"world\\\"\""),
        )
        assertEquals(SkyfallCommand.TypeText(null, "plain text"), LineParser.parseLine("""type "plain text""""))
        assertEquals(SkyfallCommand.PressEnter, LineParser.parseLine("enter"))
        assertEquals(SkyfallCommand.Scroll("down"), LineParser.parseLine("scroll down"))
        assertEquals(SkyfallCommand.GlobalNav("back"), LineParser.parseLine("back"))
        assertEquals(SkyfallCommand.OpenApp("Gmail"), LineParser.parseLine("""open_app "Gmail""""))
        assertEquals(
            SkyfallCommand.OpenUrl("https://example.com"),
            LineParser.parseLine("""open_url "example.com""""),
        )
        assertEquals(
            SkyfallCommand.ComposeEmail("a@b.com", "Meeting", "Are you coming?"),
            LineParser.parseLine("""compose_email "a@b.com" "Meeting" "Are you coming?""""),
        )
        assertEquals(
            SkyfallCommand.GuideHighlight(5, null, null, "Tap Send"),
            LineParser.parseLine("""guide #5 "Tap Send""""),
        )
        assertEquals(
            SkyfallCommand.Heard("Open LinkedIn and tap post"),
            LineParser.parseLine("""heard "Open LinkedIn and tap post""""),
        )
        assertEquals(SkyfallCommand.WaitMs(400), LineParser.parseLine("wait 400"))
        assertEquals(SkyfallCommand.Done("All set"), LineParser.parseLine("""done "All set""""))
    }

    @Test
    fun ignoresCommentsAndMarkdownNoise() {
        assertNull(LineParser.parseLine("# comment"))
        assertNull(LineParser.parseLine("```"))
        assertNull(LineParser.parseLine("   "))
        assertEquals(SkyfallCommand.TapIndex(2), LineParser.parseLine("- `tap #2`"))
    }
}

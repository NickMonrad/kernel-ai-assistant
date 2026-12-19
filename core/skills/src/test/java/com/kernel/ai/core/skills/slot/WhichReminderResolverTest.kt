package com.kernel.ai.core.skills.slot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** #2789 — reading a which-one reminder reply against the candidates the question listed. */
class WhichReminderResolverTest {

    private fun epoch(dateTime: LocalDateTime): Long =
        dateTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    // Wednesday 16 Dec 2026: a 7:00 am and a 7:00 pm reminder.
    private val morning = WhichReminderCandidate(1L, epoch(LocalDateTime.of(2026, 12, 16, 7, 0)))
    private val evening = WhichReminderCandidate(2L, epoch(LocalDateTime.of(2026, 12, 16, 19, 0)))
    private val amPmPair = listOf(morning, evening)

    // Thursday 17 Dec 2026 and Friday 18 Dec 2026, both 9:00 am.
    private val thursday = WhichReminderCandidate(3L, epoch(LocalDateTime.of(2026, 12, 17, 9, 0)))
    private val friday = WhichReminderCandidate(4L, epoch(LocalDateTime.of(2026, 12, 18, 9, 0)))
    private val dayPair = listOf(thursday, friday)

    @Test
    fun `a bare hour picks the only reminder at that hour`() {
        // Only the 7 pm reminder exists; "at 7" covers 07:00 and 19:00, so it picks the pm one.
        val result = WhichReminderResolver.resolve("the one at 7", listOf(evening))
        assertEquals(WhichReminderResolution.Selected(listOf(2L)), result)
    }

    @Test
    fun `a bare hour that matches both the am and the pm one re-asks`() {
        val result = WhichReminderResolver.resolve("the one at 7", amPmPair)
        assertEquals(WhichReminderResolution.Reask, result)
    }

    @Test
    fun `an explicit am picks the am reminder`() {
        val result = WhichReminderResolver.resolve("at 7am", amPmPair)
        assertEquals(WhichReminderResolution.Selected(listOf(1L)), result)
    }

    @Test
    fun `an explicit pm picks the pm reminder`() {
        val result = WhichReminderResolver.resolve("at 7pm", amPmPair)
        assertEquals(WhichReminderResolution.Selected(listOf(2L)), result)
    }

    @Test
    fun `a bare 12 re-asks because it covers noon and midnight`() {
        val result = WhichReminderResolver.resolve("at 12", amPmPair)
        assertEquals(WhichReminderResolution.Reask, result)
    }

    @Test
    fun `a day picks the reminder on that day`() {
        val result = WhichReminderResolver.resolve("the Friday one", dayPair)
        assertEquals(WhichReminderResolution.Selected(listOf(4L)), result)
    }

    @Test
    fun `a bare day word picks the reminder on that day`() {
        val result = WhichReminderResolver.resolve("friday", dayPair)
        assertEquals(WhichReminderResolution.Selected(listOf(4L)), result)
    }

    @Test
    fun `an ordinal word picks the reminder in that position`() {
        val result = WhichReminderResolver.resolve("the second one", dayPair)
        assertEquals(WhichReminderResolution.Selected(listOf(4L)), result)
    }

    @Test
    fun `first picks the first reminder`() {
        val result = WhichReminderResolver.resolve("first", dayPair)
        assertEquals(WhichReminderResolution.Selected(listOf(3L)), result)
    }

    @Test
    fun `last picks the final reminder`() {
        val result = WhichReminderResolver.resolve("the last one", dayPair)
        assertEquals(WhichReminderResolution.Selected(listOf(4L)), result)
    }

    @Test
    fun `an ordinal past the end re-asks`() {
        val result = WhichReminderResolver.resolve("the third one", dayPair)
        assertEquals(WhichReminderResolution.Reask, result)
    }

    @Test
    fun `both removes every reminder`() {
        val result = WhichReminderResolver.resolve("both", dayPair)
        assertEquals(WhichReminderResolution.Selected(listOf(3L, 4L)), result)
    }

    @Test
    fun `all of them removes every reminder`() {
        val result = WhichReminderResolver.resolve("all of them", dayPair)
        assertEquals(WhichReminderResolution.Selected(listOf(3L, 4L)), result)
    }

    @Test
    fun `a reply that is not an answer is not an answer`() {
        val result = WhichReminderResolver.resolve("banana", dayPair)
        assertEquals(WhichReminderResolution.NotAnAnswer, result)
    }

    @Test
    fun `either re-asks instead of removing every reminder`() {
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("either", dayPair))
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("either of them", dayPair))
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("either one", dayPair))
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("each", dayPair))
    }

    @Test
    fun `both with three candidates re-asks but all removes them`() {
        val triple = dayPair + WhichReminderCandidate(5L, epoch(LocalDateTime.of(2026, 12, 19, 9, 0)))
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("both", triple))
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("both of them", triple))
        assertEquals(WhichReminderResolution.Selected(listOf(3L, 4L, 5L)), WhichReminderResolver.resolve("all", triple))
        assertEquals(WhichReminderResolution.Selected(listOf(3L, 4L, 5L)), WhichReminderResolver.resolve("all of them", triple))
    }

    @Test
    fun `a change of topic is not an answer`() {
        assertEquals(WhichReminderResolution.NotAnAnswer, WhichReminderResolver.resolve("set a timer for 5 minutes", dayPair))
        assertEquals(WhichReminderResolution.NotAnAnswer, WhichReminderResolver.resolve("what's the weather on friday", dayPair))
        assertEquals(WhichReminderResolution.NotAnAnswer, WhichReminderResolver.resolve("the last time", dayPair))
    }

    @Test
    fun `a negation re-asks and never deletes`() {
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("not the friday one, the thursday one", dayPair))
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("don't delete anything", dayPair))
    }

    @Test
    fun `a day-of-month answer picks the day of the month before position`() {
        // Thursday 1 Jan and Thursday 8 Jan 2026, both 9:00 am: the labels show dates, so "the 8th" is the 8th.
        val jan1 = WhichReminderCandidate(1L, epoch(LocalDateTime.of(2026, 1, 1, 9, 0)))
        val jan8 = WhichReminderCandidate(2L, epoch(LocalDateTime.of(2026, 1, 8, 9, 0)))
        val pair = listOf(jan1, jan8)
        assertEquals(WhichReminderResolution.Selected(listOf(2L)), WhichReminderResolver.resolve("the 8th", pair))
        assertEquals(WhichReminderResolution.Selected(listOf(1L)), WhichReminderResolver.resolve("the 1st", pair))
    }

    @Test
    fun `a time that matches nothing re-asks`() {
        val result = WhichReminderResolver.resolve("the one at 3", dayPair)
        assertEquals(WhichReminderResolution.Reask, result)
    }

    @Test
    fun `a day that matches nothing re-asks`() {
        val result = WhichReminderResolver.resolve("the monday one", dayPair)
        assertEquals(WhichReminderResolution.Reask, result)
    }

    @Test
    fun `no candidates re-asks`() {
        val result = WhichReminderResolver.resolve("both", emptyList())
        assertEquals(WhichReminderResolution.Reask, result)
    }

    @Test
    fun `candidates round-trip through the pending param`() {
        assertEquals("[1,2]", WhichReminderResolver.selectionJson(listOf(1L, 2L)))
        val parsed = WhichReminderResolver.parseCandidates(
            """[{"id":1,"time":${epoch(LocalDateTime.of(2026, 12, 16, 7, 0))}},""" +
                """{"id":2}]""",
        )
        assertEquals(2, parsed.size)
        assertEquals(1L, parsed[0].id)
        assertEquals(2L, parsed[1].id)
    }

    @Test
    fun `an ordinal with a day suffix never falls back to a position`() {
        // Nothing falls on the 3rd or the 21st, so these re-ask instead of deleting candidate #3 or #21.
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("the 3rd", dayPair))
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("the 21st", dayPair))
    }

    @Test
    fun `a date that disagrees with the position re-asks`() {
        // The reminder on the 1st is the second one listed, so "the 1st" could mean either. Re-ask.
        val fifth = WhichReminderCandidate(5L, epoch(LocalDateTime.of(2026, 12, 5, 9, 0)))
        val first = WhichReminderCandidate(6L, epoch(LocalDateTime.of(2026, 12, 1, 9, 0)))
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("the 1st", listOf(fifth, first)))
    }

    @Test
    fun `a date that agrees with the position selects that reminder`() {
        // Only the Thursday 17th reminder falls on the 17th, and no position 17 exists to disagree with it.
        assertEquals(WhichReminderResolution.Selected(listOf(3L)), WhichReminderResolver.resolve("the 17th", dayPair))
    }

    @Test
    fun `the 7 o'clock one with an am pm pair re-asks`() {
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("the 7 o'clock one", amPmPair))
    }

    @Test
    fun `a number word with pm picks the pm reminder`() {
        assertEquals(WhichReminderResolution.Selected(listOf(2L)), WhichReminderResolver.resolve("seven pm", amPmPair))
        assertEquals(WhichReminderResolution.Selected(listOf(1L)), WhichReminderResolver.resolve("seven", listOf(morning)))
    }

    @Test
    fun `a part of day is an answer that re-asks`() {
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("the morning one", dayPair))
    }

    @Test
    fun `a day and time pair must match both`() {
        assertEquals(WhichReminderResolution.Selected(listOf(4L)), WhichReminderResolver.resolve("the friday one at 9", dayPair))
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("the friday one at 5", dayPair))
    }

    @Test
    fun `every one removes every reminder`() {
        assertEquals(WhichReminderResolution.Selected(listOf(3L, 4L)), WhichReminderResolver.resolve("every one", dayPair))
    }

    @Test
    fun `neither none and keep them decline`() {
        assertEquals(WhichReminderResolution.Decline, WhichReminderResolver.resolve("neither", dayPair))
        assertEquals(WhichReminderResolution.Decline, WhichReminderResolver.resolve("none", dayPair))
        assertEquals(WhichReminderResolution.Decline, WhichReminderResolver.resolve("keep them", dayPair))
    }

    // #2816 — part-of-day answers.

    @Test
    fun `the morning one picks the am reminder when the pm one is in the evening`() {
        // amPmPair: 7:00 am (morning) and 7:00 pm (evening).
        assertEquals(WhichReminderResolution.Selected(listOf(1L)), WhichReminderResolver.resolve("the morning one", amPmPair))
    }

    @Test
    fun `the evening one and the night one pick the pm reminder`() {
        assertEquals(WhichReminderResolution.Selected(listOf(2L)), WhichReminderResolver.resolve("the evening one", amPmPair))
        assertEquals(WhichReminderResolution.Selected(listOf(2L)), WhichReminderResolver.resolve("the night one", amPmPair))
    }

    @Test
    fun `a bare part of day picks the only reminder in that part`() {
        assertEquals(WhichReminderResolution.Selected(listOf(1L)), WhichReminderResolver.resolve("morning", amPmPair))
        assertEquals(WhichReminderResolution.Selected(listOf(2L)), WhichReminderResolver.resolve("evening", amPmPair))
    }

    @Test
    fun `part of day boundaries morning before noon afternoon to five evening from five`() {
        val eleven = WhichReminderCandidate(1L, epoch(LocalDateTime.of(2026, 12, 16, 11, 0)))
        val noon = WhichReminderCandidate(2L, epoch(LocalDateTime.of(2026, 12, 16, 12, 0)))
        val fivePm = WhichReminderCandidate(3L, epoch(LocalDateTime.of(2026, 12, 16, 17, 0)))
        val trio = listOf(eleven, noon, fivePm)
        // 11:00 is morning, 12:00 is afternoon (not morning), 17:00 is evening (not afternoon).
        assertEquals(WhichReminderResolution.Selected(listOf(1L)), WhichReminderResolver.resolve("the morning one", trio))
        assertEquals(WhichReminderResolution.Selected(listOf(2L)), WhichReminderResolver.resolve("the afternoon one", trio))
        assertEquals(WhichReminderResolution.Selected(listOf(3L)), WhichReminderResolver.resolve("the evening one", trio))
        assertEquals(WhichReminderResolution.Selected(listOf(3L)), WhichReminderResolver.resolve("the night one", trio))
    }

    @Test
    fun `two morning candidates re-ask`() {
        val sevenAm = WhichReminderCandidate(1L, epoch(LocalDateTime.of(2026, 12, 16, 7, 0)))
        val nineAm = WhichReminderCandidate(2L, epoch(LocalDateTime.of(2026, 12, 16, 9, 0)))
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("the morning one", listOf(sevenAm, nineAm)))
    }

    // #2816 — keep both / delete both / remove both.

    @Test
    fun `keep both declines and deletes nothing`() {
        assertEquals(WhichReminderResolution.Decline, WhichReminderResolver.resolve("keep both", dayPair))
        assertEquals(WhichReminderResolution.Decline, WhichReminderResolver.resolve("keep both of them", dayPair))
    }

    @Test
    fun `delete both and remove both count as both with exactly two candidates`() {
        assertEquals(WhichReminderResolution.Selected(listOf(3L, 4L)), WhichReminderResolver.resolve("delete both", dayPair))
        assertEquals(WhichReminderResolution.Selected(listOf(3L, 4L)), WhichReminderResolver.resolve("remove both", dayPair))
        assertEquals(WhichReminderResolution.Selected(listOf(3L, 4L)), WhichReminderResolver.resolve("delete both of them", dayPair))
    }

    @Test
    fun `delete both with three candidates re-asks`() {
        val triple = dayPair + WhichReminderCandidate(5L, epoch(LocalDateTime.of(2026, 12, 19, 9, 0)))
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("delete both", triple))
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("remove both", triple))
    }

    // #2816 — position ordinals on a same-date set.

    @Test
    fun `the 2nd one on a same-date set is list position 2`() {
        // amPmPair: both on Wed 16 Dec, so the date carries no information and "the 2nd one" is the second listed.
        assertEquals(WhichReminderResolution.Selected(listOf(2L)), WhichReminderResolver.resolve("the 2nd one", amPmPair))
        assertEquals(WhichReminderResolution.Selected(listOf(1L)), WhichReminderResolver.resolve("the 1st one", amPmPair))
    }

    @Test
    fun `the 2nd one when dates differ keeps the date-first rule`() {
        // dayPair: Thu 17 and Fri 18, dates differ, so "the 2nd one" reads as the 2nd of the month, which matches
        // nothing and re-asks rather than deleting the reminder in position 2.
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("the 2nd one", dayPair))
    }

    // #2816 review round 1 — night overlaps evening, so 11pm and 1am are both night.

    private val elevenPm = WhichReminderCandidate(6L, epoch(LocalDateTime.of(2026, 12, 16, 23, 0)))
    private val oneAm = WhichReminderCandidate(7L, epoch(LocalDateTime.of(2026, 12, 17, 1, 0)))
    private val lateNightPair = listOf(elevenPm, oneAm)

    @Test
    fun `the night one re-asks when an 11pm and a 1am reminder are both night`() {
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("the night one", lateNightPair))
    }

    @Test
    fun `the evening one picks the 11pm reminder`() {
        assertEquals(WhichReminderResolution.Selected(listOf(6L)), WhichReminderResolver.resolve("the evening one", lateNightPair))
    }

    // #2816 review round 1 — "tonight", "this morning" and "in the morning" are part-of-day answers.

    @Test
    fun `tonight is evening or night so the 11pm and 1am pair re-asks`() {
        assertEquals(WhichReminderResolution.Reask, WhichReminderResolver.resolve("tonight", lateNightPair))
    }

    @Test
    fun `tonight picks the only evening reminder when the other is in the afternoon`() {
        val afternoon = WhichReminderCandidate(8L, epoch(LocalDateTime.of(2026, 12, 16, 14, 0)))
        assertEquals(WhichReminderResolution.Selected(listOf(6L)), WhichReminderResolver.resolve("tonight", listOf(afternoon, elevenPm)))
    }

    @Test
    fun `this morning and in the morning pick the morning reminder`() {
        assertEquals(WhichReminderResolution.Selected(listOf(1L)), WhichReminderResolver.resolve("this morning", amPmPair))
        assertEquals(WhichReminderResolution.Selected(listOf(1L)), WhichReminderResolver.resolve("in the morning", amPmPair))
    }
}
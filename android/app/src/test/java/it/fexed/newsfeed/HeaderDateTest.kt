package it.fexed.newsfeed

import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HeaderDateTest {
    @Test
    fun dateUsesLocaleAndLocalTimeZone() {
        val utc = TimeZone.getTimeZone("UTC")
        val date = GregorianCalendar(utc).apply {
            clear()
            set(2026, Calendar.DECEMBER, 27, 0, 30)
        }.timeInMillis
        val english = formatHeaderDate(date, Locale.US, utc)
        val italian = formatHeaderDate(date, Locale.ITALY, utc)

        assertTrue(english.contains("27"))
        assertTrue(english.contains("Dec"))
        assertTrue(italian.contains("27"))
        assertNotEquals(english, italian)
        assertTrue(formatHeaderDate(date, Locale.US, TimeZone.getTimeZone("GMT-08:00")).contains("26"))
        assertNotEquals(english, formatHeaderDate(date + 86_400_000, Locale.US, utc))
    }
}

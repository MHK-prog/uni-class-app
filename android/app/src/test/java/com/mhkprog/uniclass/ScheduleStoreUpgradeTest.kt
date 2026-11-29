package com.mhkprog.uniclass

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ScheduleStoreUpgradeTest {
    @Test
    fun existingCoursesSchedulesNotesAndEventsSurviveAnAppVersionUpgrade() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = context.getSharedPreferences("eclass-native", Context.MODE_PRIVATE)
        preferences.edit().clear().putString("state-v1", previousReleaseSnapshot).commit()

        val upgradedStore = ScheduleStore(context)
        val loadedCourse = upgradedStore.state.courses.single()
        assertEquals("درس قبلی", loadedCourse.title)
        assertEquals("استاد قبلی", loadedCourse.teacher)
        assertEquals("course-to-keep", loadedCourse.id)
        assertEquals("شنبه", loadedCourse.scheduleByWeek[0].single().day)
        assertEquals("08:30", loadedCourse.scheduleByWeek[0].single().start)
        assertEquals("https://example.com", loadedCourse.links.single().url)
        assertEquals("یادداشت قبلی", loadedCourse.notes.single().title)
        assertEquals("رویداد قبلی", upgradedStore.state.events.single().title)
        assertEquals("2025-09-20", upgradedStore.state.termStartDate)
        assertTrue(upgradedStore.state.preferences.classAlarmsEnabled)
        assertEquals(20, upgradedStore.state.preferences.alarmMinutesBefore)

        upgradedStore.update { it.copy(preferences = it.preferences.copy(accent = "blue")) }
        val reopenedStore = ScheduleStore(context)
        val savedCourse = reopenedStore.state.courses.single()
        assertEquals("درس قبلی", savedCourse.title)
        assertEquals("کلاس ۲۰۲", savedCourse.className)
        assertEquals("14:30", savedCourse.scheduleByWeek[1].single().end)
        assertEquals("https://example.com", savedCourse.links.single().url)
        assertEquals("متن یادداشت", savedCourse.notes.single().text)
        assertEquals("رویداد قبلی", reopenedStore.state.events.single().title)
        assertEquals("blue", reopenedStore.state.preferences.accent)
        assertTrue(reopenedStore.state.preferences.classAlarmsEnabled)
        assertEquals(20, reopenedStore.state.preferences.alarmMinutesBefore)
        assertFalse(reopenedStore.state.courses.isEmpty())
        assertTrue(preferences.contains("state-v1"))
    }

    private companion object {
        // This is the on-device SharedPreferences snapshot shape used by released builds.
        const val previousReleaseSnapshot = """
            {
              "formatVersion": 9,
              "cycle": {"termStartDate": "2025-09-20"},
              "courses": [{
                "id": "course-to-keep",
                "title": "درس قبلی",
                "teacher": "استاد قبلی",
                "className": "کلاس ۲۰۲",
                "scheduleByWeek": [
                  [{"day": "شنبه", "start": "08:30", "end": "10:00"}],
                  [{"day": "دوشنبه", "start": "13:00", "end": "14:30"}]
                ],
                "links": [{"id": "link-to-keep", "title": "لینک قبلی", "url": "https://example.com"}],
                "notes": [{"id": "note-to-keep", "title": "یادداشت قبلی", "text": "متن یادداشت"}]
              }],
              "events": [{"id": "event-to-keep", "title": "رویداد قبلی", "date": "2025-09-20"}],
              "preferences": {"theme": "dark", "accent": "purple", "classAlarmsEnabled": true, "alarmMinutesBefore": 20}
            }
        """
    }
}

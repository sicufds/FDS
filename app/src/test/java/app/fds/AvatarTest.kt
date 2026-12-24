package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarTest {
    @Test fun greetsByTime() {
        assertEquals("早上好", Avatar.greeting(8))
        assertEquals("下午好", Avatar.greeting(15))
        assertEquals("晚上好", Avatar.greeting(22))
        assertEquals("夜深了", Avatar.greeting(2))
    }

    @Test fun moodFollowsWorkAndTime() {
        assertEquals("working", Avatar.mood(2, true))
        assertEquals("sleepy", Avatar.mood(3, false))
        assertEquals("idle", Avatar.mood(15, false))
    }

    @Test fun lineStaysTheSameAllDay() {
        assertEquals(Avatar.line(100, 9), Avatar.line(100, 21))
        assertTrue(Avatar.line(100, 2).contains("休息"))
    }
}

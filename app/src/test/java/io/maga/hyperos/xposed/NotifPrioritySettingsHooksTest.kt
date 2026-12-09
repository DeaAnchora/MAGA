package io.maga.hyperos.xposed

import java.lang.reflect.InvocationTargetException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifPrioritySettingsHooksTest {
    class NoOemAccessor {
        fun isImportanceLockedByCriticalDeviceFunction() = true
    }
    class WithOemAccessor(private val locked: Boolean) {
        fun isImportanceLockedByOEM() = locked
    }
    class BrokenOemAccessor {
        fun isImportanceLockedByOEM(): Boolean = error("cannot read OEM lock")
    }

    @Test fun missingOemAccessorIsNotAnOemLock() {
        assertFalse(isLockedByOptionalOemMethod(NoOemAccessor()))
    }

    @Test fun existingOemAccessorPreservesBothValues() {
        assertTrue(isLockedByOptionalOemMethod(WithOemAccessor(true)))
        assertFalse(isLockedByOptionalOemMethod(WithOemAccessor(false)))
    }

    @Test fun brokenOemAccessorDoesNotSilentlyUnlockChannel() {
        assertThrows(InvocationTargetException::class.java) {
            isLockedByOptionalOemMethod(BrokenOemAccessor())
        }
    }
}

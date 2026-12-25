package pl.szybkatv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.szybkatv.core.TypeKey

class TypeKeyTest {
    @Test fun okOpensCategoriesOnlyOnPurpose() {
        assertFalse(TypeKey.ignore(0, 5_000, null)) // the type selected long ago
        assertTrue(TypeKey.ignore(0, 5_200, 5_000)) // a double OK
        assertTrue(TypeKey.ignore(0, 5_599, 5_000))
        assertFalse(TypeKey.ignore(0, 5_600, 5_000))
        assertTrue(TypeKey.ignore(1, 9_000, 5_000)) // a held OK
        assertTrue(TypeKey.ignore(3, 9_000, null))
    }
}

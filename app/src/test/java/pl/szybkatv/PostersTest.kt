package pl.szybkatv

import org.junit.Assert.*
import org.junit.Test

class PostersTest {
    @Test fun onlyOwnThumbnails() {
        val ok = Launcher.hash("x") + ".jpg"
        assertEquals(ok, Posters.name("/$ok"))
        for (bad in listOf("", "/", "/../databases/tv.db", "/$ok/../../databases/tv.db", "/a/$ok", "/${ok.uppercase()}", "/tv.db", "/$ok\n", "/..%2f$ok")) assertNull(bad, Posters.name(bad))
    }
}

package hub.accounts

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.io.TempDir
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

class HtpasswdTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun `an update replaces the file whole, keeps line order and stays owner-only`() =
        runBlocking {
            val path = dir.resolve("htpasswd").also { it.writeText("thomas:a\n\nhub-bot:b\n") }
            val htpasswd = Htpasswd(path)
            htpasswd.update { it["dan"] = "c" }
            htpasswd.update { it["thomas"] = "d" }
            assertEquals("thomas:d\nhub-bot:b\ndan:c\n", path.readText())
            assertEquals(listOf("thomas", "hub-bot", "dan"), htpasswd.users())
            assertEquals(
                "rw-------",
                PosixFilePermissions.toString(
                    withContext(Dispatchers.IO) {
                        Files.getPosixFilePermissions(path)
                    },
                ),
            )
            assertEquals(
                listOf(".htpasswd.lock", "htpasswd"),
                withContext(Dispatchers.IO) {
                    Files.list(dir)
                }.map { it.fileName.toString() }.sorted().toList(),
            )
        }

    @Test
    fun `a new password is 24 letters and digits, hashed as htpasswd -B writes it`() {
        val password = newPassword()
        val hash = bcrypt(password)
        assertEquals(true, Regex("[A-Za-z0-9]{24}").matches(password))
        assertEquals("$2y$12$", hash.take(7))
        assertEquals(true, BCryptPasswordEncoder().matches(password, hash))
    }
}

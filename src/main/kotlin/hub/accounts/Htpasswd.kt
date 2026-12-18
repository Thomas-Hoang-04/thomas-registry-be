package hub.accounts

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.readLines
import kotlin.io.path.writeText

private val OWNER_ONLY = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))

class Htpasswd(
    private val path: Path,
) {
    private val lock = Mutex()

    fun users(): List<String> = read().keys.toList()

    suspend fun accepts(
        user: String,
        password: String,
    ): Boolean {
        val hash = read()[user] ?: return false
        return withContext(Dispatchers.Default) { passwordMatches(password, hash) }
    }

    suspend fun update(change: (MutableMap<String, String>) -> Unit): Path =
        lock.withLock {
            val lines = read()
            change(lines)
            withContext(Dispatchers.IO) {
                Files.createTempFile(path.parent, ".htpasswd", ".tmp", OWNER_ONLY).let { tmp ->
                    tmp.writeText(lines.entries.joinToString("") { (user, hash) -> "$user:$hash\n" })
                    Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE)
                }
            }
        }

    private fun read() =
        path
            .readLines()
            .filter { it.isNotBlank() }
            .associateTo(LinkedHashMap()) { it.substringBefore(":") to it.substringAfter(":") }
}

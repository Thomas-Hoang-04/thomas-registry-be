package hub

import kotlinx.serialization.json.Json
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

private val pretty = Json { prettyPrint = true }

fun contract(
    route: String,
    body: String,
) {
    val folder = Path.of("..", "contract").createDirectories()
    folder.resolve("$route.json").writeText(pretty.encodeToString(Json.parseToJsonElement(body)) + "\n")
}

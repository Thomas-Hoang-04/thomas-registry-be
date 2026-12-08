package hub.events

import kotlin.test.Test
import kotlin.test.assertEquals

class ToolLabelTest {
    @Test
    fun `docker keeps its major and minor version and the platform it runs on`() {
        assertEquals("docker 27.3 · linux/arm64", toolLabel(DOCKER_AGENT))
    }

    @Test
    fun `crane drops the leading v`() {
        assertEquals("crane 0.20", toolLabel("crane/v0.20.2 go-containerregistry/v0.20.2"))
    }

    @Test
    fun `another agent keeps its first product, cut to 40 characters`() {
        assertEquals("a-client-that-names-no-version-at-all/de", toolLabel("a-client-that-names-no-version-at-all/dev (linux)"))
    }
}

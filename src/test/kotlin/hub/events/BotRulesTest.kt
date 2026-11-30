package hub.events

import kotlin.test.Test
import kotlin.test.assertEquals

class BotRulesTest {
    private val rules = BotRules("172.28.0.0/24", HUB_AGENT, TRIVY_AGENT)

    private fun broken(
        addr: String = INSIDE,
        agent: String = HUB_AGENT,
        method: String = "HEAD",
        tag: String? = "1.4.2",
    ) = rules.broken(event("pull", tag = tag, actor = "hub-bot", addr = addr, agent = agent, method = method))

    @Test
    fun `the hub's own requests and a check's one GET break no rule`() {
        assertEquals(null, broken())
        assertEquals(null, broken(tag = null))
        assertEquals(null, broken(method = "GET", tag = null))
        assertEquals(null, broken(addr = "172.28.0.5", agent = TRIVY_AGENT, method = "GET", tag = null))
    }

    @Test
    fun `an address outside the backend network breaks address`() {
        assertEquals("address", broken(addr = OUTSIDE))
        assertEquals("address", broken(addr = "172.28.1.5:41234"))
        assertEquals("address", broken(addr = OUTSIDE, agent = DOCKER_AGENT, method = "GET"))
    }

    @Test
    fun `any other user agent breaks client`() {
        assertEquals("client", broken(agent = DOCKER_AGENT))
        assertEquals("client", broken(agent = "trivy/0.77.0", method = "GET", tag = null))
        assertEquals("client", broken(agent = "$HUB_AGENT extra"))
    }

    @Test
    fun `a GET for a tag, or a HEAD from Trivy, breaks request`() {
        assertEquals("request", broken(method = "GET"))
        assertEquals("request", broken(agent = TRIVY_AGENT, tag = null))
        assertEquals("request", broken(agent = TRIVY_AGENT, method = "GET"))
    }
}

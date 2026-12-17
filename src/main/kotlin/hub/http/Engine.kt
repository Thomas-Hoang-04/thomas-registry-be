package hub.http

import io.ktor.server.engine.connector
import io.ktor.server.netty.NettyApplicationEngine

fun NettyApplicationEngine.Configuration.h2cConnector(bindPort: Int) {
    connector { port = bindPort }
    enableHttp2 = true
    enableH2c = true
}

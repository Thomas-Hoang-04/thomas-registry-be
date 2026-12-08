package hub.events

private const val LABEL_MAX = 40
private val VERSION = Regex("""^v?(\d+\.\d+)""")
private val OS = Regex("""\bos/(\S+)""")
private val ARCH = Regex("""\barch/(\S+)""")

fun toolLabel(userAgent: String): String {
    val first = userAgent.substringBefore(' ')
    val version = VERSION.find(first.substringAfter('/', ""))?.groupValues?.get(1)
    val product = if (version == null) first.take(LABEL_MAX) else "${first.substringBefore('/')} $version"
    val os = OS.find(userAgent)?.groupValues?.get(1)
    val arch = ARCH.find(userAgent)?.groupValues?.get(1)
    return if (os != null && arch != null) "$product · $os/$arch" else product
}

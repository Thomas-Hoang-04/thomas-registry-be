package hub.scanning

fun trivyVersion(): String =
    ProcessBuilder("trivy", "--version")
        .start()
        .inputReader()
        .readLine()
        .removePrefix("Version: ")

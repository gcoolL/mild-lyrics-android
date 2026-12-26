package lyrics.app

/** The songs, served as a device on the network serves its files. */
internal class Host(val files: Map<String, ByteArray>) : AutoCloseable {
    private val me = java.net.NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
        .first { it is java.net.Inet4Address && it.isSiteLocalAddress }
    private val s = java.net.ServerSocket(0, 20, me)
    fun link(n: String) = "http://${me.hostAddress}:${s.localPort}/c/$n"
    init {
        Thread { while (!s.isClosed) runCatching { val c = s.accept(); Thread { runCatching { c.use(::answer) } }.start() } }.start()
    }
    private fun answer(c: java.net.Socket) {
        val head = c.getInputStream().bufferedReader().let { i -> generateSequence { i.readLine()?.ifEmpty { null } }.toList() }
        val b = files[head[0].split(" ")[1].substringAfterLast("/")] ?: return
        val range = head.firstOrNull { it.startsWith("Range:", true) }?.substringAfter("bytes=")?.split("-")
        val from = range?.get(0)?.toIntOrNull() ?: 0
        val to = minOf(range?.getOrNull(1)?.toIntOrNull() ?: (b.size - 1), b.size - 1)
        val o = c.getOutputStream()
        o.write(("HTTP/1.1 ${if (range != null) "206 Partial Content" else "200 OK"}\r\nContent-Type: audio/wav\r\nAccept-Ranges: bytes\r\n" +
            "Content-Length: ${to - from + 1}\r\nContent-Range: bytes $from-$to/${b.size}\r\nConnection: close\r\n\r\n").toByteArray())
        o.write(b, from, to - from + 1); o.flush()
    }
    override fun close() = s.close()
}

/** Half a minute of a quiet tone. */
internal fun wav(): ByteArray {
    val rate = 16000; val n = rate * 30; val b = java.nio.ByteBuffer.allocate(44 + n * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    b.put("RIFF".toByteArray()).putInt(36 + n * 2).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
        .putInt(rate).putInt(rate * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(n * 2)
    for (i in 0 until n) b.putShort((Math.sin(i * 0.17) * 900).toInt().toShort())
    return b.array()
}

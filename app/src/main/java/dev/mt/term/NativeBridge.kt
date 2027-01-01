package dev.mt.term

object NativeBridge {
    init { System.loadLibrary("mterm") }
    external fun create(shell: String, home: String, rows: Int, cols: Int): Long
    external fun destroy(h: Long)
    external fun write(h: Long, data: ByteArray)
    external fun resize(h: Long, rows: Int, cols: Int)
    external fun generation(h: Long): Int
    external fun exitCode(h: Long): Int
    external fun appCursor(h: Long): Boolean
    external fun snapshot(h: Long, scroll: Int, out: IntArray): Int
}

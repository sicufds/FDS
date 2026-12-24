package app.fds.modules

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/** A single, complete ZIP32 archive. Never extract paths onto the filesystem. */
internal object ModuleContainer {
    const val SUFFIX = ".fdsmod"

    fun validate(bytes: ByteArray, entries: Map<String, ByteArray>) {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun u16(i: Int) = b.getShort(i).toInt() and 65535
        fun size(i: Int) = b.getInt(i).also { require(it in 0..bytes.size) }
        val end = bytes.size - 22
        require(end >= 0 && b.getInt(end) == 0x06054b50 && u16(end+20) == 0)
        require(b.getInt(end+4) == 0 && u16(end+8) == entries.size && u16(end+10) == entries.size)
        val start = size(end+16)
        require(start + size(end+12) == end)
        var at = start
        var local = 0
        for ((path, data) in entries) {
            require(at+46 <= end && b.getInt(at) == 0x02014b50)
            require(size(at+42) == local && local+30 <= start && b.getInt(local) == 0x04034b50)
            val flags = u16(at+8)
            require((flags and 1) == 0 && flags == u16(local+6))
            require(u16(at+10) == u16(local+8) && u16(at+10) in setOf(0,8))
            val n = u16(at+28)
            require(n == path.length && n == u16(local+26))
            require(at+46+n <= end && local+30+n <= start && u16(at+34) == 0)
            for (i in path.indices) {
                require(bytes[at+46+i] == path[i].code.toByte() && bytes[local+30+i] == bytes[at+46+i])
            }
            val crc = CRC32().apply { update(data) }.value.toInt()
            require(b.getInt(at+16) == crc && b.getInt(at+24) == data.size)
            val compressed = size(at+20)
            var next = local+30+n+u16(local+28)+compressed
            require(next <= start)
            if ((flags and 8) != 0) {
                if (b.getInt(next) == 0x08074b50) next += 4
                require(next+12 <= start && b.getInt(next) == crc &&
                    b.getInt(next+4) == compressed && b.getInt(next+8) == data.size)
                next += 12
            } else {
                require(b.getInt(local+14) == crc && b.getInt(local+18) == compressed &&
                    b.getInt(local+22) == data.size)
            }
            local = next
            at += 46+n+u16(at+30)+u16(at+32)
        }
        require(at == end && local == start)
    }
}

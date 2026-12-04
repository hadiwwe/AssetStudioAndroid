package com.assetstudio.unity

internal class BinaryCursor(private val bytes: ByteArray, start: Int = 0, private val limit: Int = bytes.size) {
    var position: Int = start
        private set
    fun requireBytes(count: Int) {
        require(count >= 0 && position.toLong() + count <= limit.toLong()) { "Unexpected end of Unity data at offset $position (need $count bytes)" }
    }
    fun u8(): Int { requireBytes(1); return bytes[position++].toInt() and 0xff }
    fun u16be(): Int = (u8() shl 8) or u8()
    fun u32be(): Long = (u8().toLong() shl 24) or (u8().toLong() shl 16) or (u8().toLong() shl 8) or u8().toLong()
    fun i32be(): Int = u32be().toInt()
    fun i64be(): Long = (u32be() shl 32) or u32be()
    fun cString(maxLength: Int = 4096): String {
        val out = ArrayList<Byte>(); var count = 0
        while (true) { val b = u8(); if (b == 0) break; out.add(b.toByte()); count++; require(count <= maxLength) { "Unity string exceeds $maxLength bytes" } }
        return out.toByteArray().toString(Charsets.UTF_8)
    }
    fun bytes(count: Int): ByteArray { requireBytes(count); return bytes.copyOfRange(position, position + count).also { position += count } }
    fun skip(count: Int) { requireBytes(count); position += count }
}

package app.zorik.player.core.io

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The bytes are spelled out because they are already on users' phones. */
class NullableUtfTest {

    @Test
    fun `a missing string is one zero byte`() {
        assertArrayEquals(byteArrayOf(0), write(null))
        assertNull(read(byteArrayOf(0)))
    }

    @Test
    fun `a string is a one byte, its two-byte length and its text`() {
        val stored = byteArrayOf(1, 0, 2, 'T'.code.toByte(), 'V'.code.toByte())

        assertArrayEquals(stored, write("TV"))
        assertEquals("TV", read(stored))
    }

    @Test
    fun `an empty string is not the same as a missing one`() {
        val stored = byteArrayOf(1, 0, 0)

        assertArrayEquals(stored, write(""))
        assertEquals("", read(stored))
    }

    private fun write(value: String?): ByteArray =
        ByteArrayOutputStream().also { DataOutputStream(it).writeNullableUTF(value) }.toByteArray()

    private fun read(bytes: ByteArray): String? = DataInputStream(ByteArrayInputStream(bytes)).readNullableUTF()
}

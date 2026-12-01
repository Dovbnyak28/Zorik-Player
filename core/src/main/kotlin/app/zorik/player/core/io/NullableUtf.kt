package app.zorik.player.core.io

import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * A string that may be absent, as this app's binary files store it: one flag byte, then the string
 * only when the flag is set. The playlist snapshot, the saved sources and the EPG snapshot all use
 * it, so changing these bytes makes every file already on a user's phone unreadable.
 */
fun DataOutputStream.writeNullableUTF(value: String?) {
    writeBoolean(value != null)
    if (value != null) writeUTF(value)
}

/** Reads what [writeNullableUTF] wrote. */
fun DataInputStream.readNullableUTF(): String? = if (readBoolean()) readUTF() else null

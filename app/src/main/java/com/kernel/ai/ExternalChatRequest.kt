package com.kernel.ai

/**
 * A chat question delivered from outside the app (`chat_input`: widget voice, shortcut, intent),
 * #2959. [serial] changes on every delivery, so the same text sent again is a new delivery.
 */
data class ExternalChatRequest(val query: String, val serial: Int)

/**
 * Returns [this] when it is a delivery with text that has not been handled yet, else null.
 * A delivery with a serial at or below [handledSerial] was already opened, so a rotation, a
 * restore or a return to the screen must not open it again.
 */
fun ExternalChatRequest?.takeUnhandled(handledSerial: Int): ExternalChatRequest? =
    this?.takeIf { it.query.isNotBlank() && it.serial > handledSerial }

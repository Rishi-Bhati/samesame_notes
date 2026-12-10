package org.samesame.notes.core.model.text

import kotlin.js.ExperimentalWasmJsInterop

@OptIn(ExperimentalWasmJsInterop::class)
private fun jsNormalizeNfc(s: String): String = js("s.normalize('NFC')")

/** `String.prototype.normalize` (the browser/Node implementation of Unicode NFC). */
actual fun String.toNfc(): String = jsNormalizeNfc(this)

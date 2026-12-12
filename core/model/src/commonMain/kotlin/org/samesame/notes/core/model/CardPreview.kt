package org.samesame.notes.core.model

private const val OBJECT_REPLACEMENT = '￼'
private val INVISIBLE = setOf('​', '‌', '‍', '⁠', '﻿')

/**
 * The text a list card shows for a note's stored preview: inline-object placeholders (U+FFFC) and zero-width
 * characters dropped, blank lines removed and every line trimmed. A note that starts with blank lines (a paste, a
 * picture) would otherwise show a card made only of "..." because the card keeps just its first lines.
 */
fun String.cardPreview(): String =
    lineSequence()
        .map { line -> line.filterNot { it == OBJECT_REPLACEMENT || it in INVISIBLE }.trim() }
        .filter { it.isNotEmpty() }
        .joinToString("\n")

package com.doorking.gate.core.ui

import androidx.compose.runtime.saveable.Saver

/** Preserves empty lists across state restoration (unlike `listSaver`, which encodes empty as null). */
val StringListSaver: Saver<List<String>, ArrayList<String>> = Saver(
    save = { ArrayList(it) },
    restore = { it.toList() }
)

/** Preserves empty lists across state restoration (unlike `listSaver`, which encodes empty as null). */
val IntListSaver: Saver<List<Int>, ArrayList<Int>> = Saver(
    save = { ArrayList(it) },
    restore = { it.toList() }
)

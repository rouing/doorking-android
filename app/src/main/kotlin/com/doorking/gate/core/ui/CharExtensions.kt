package com.doorking.gate.core.ui

/** Matches ASCII digits `'0'..'9'` only, rejecting Unicode decimal digits such as Arabic-Indic numerals. */
fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

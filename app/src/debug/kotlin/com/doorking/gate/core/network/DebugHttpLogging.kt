package com.doorking.gate.core.network

import okhttp3.Interceptor
import okhttp3.logging.HttpLoggingInterceptor

internal fun createDebugHttpLoggingInterceptor(): Interceptor =
    HttpLoggingInterceptor().apply {
        level = HttpLoggingInterceptor.Level.BASIC
        redactHeader("Authorization")
        redactHeader("Cookie")
        redactHeader("Set-Cookie")
    }

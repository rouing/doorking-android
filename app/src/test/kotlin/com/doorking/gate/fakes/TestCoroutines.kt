package com.doorking.gate.fakes

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** Runs a ViewModel test body on [dispatcher] so non-volatile ViewModel state stays confined to main. */
internal fun runOnMain(dispatcher: CoroutineDispatcher, block: suspend CoroutineScope.() -> Unit): Unit =
    runBlocking(dispatcher, block)

/** Runs a blocking test barrier (latch wait, MockWebServer.takeRequest) on [Dispatchers.IO]. */
internal suspend fun <T> awaitOnIo(block: () -> T): T = withContext(Dispatchers.IO) { block() }

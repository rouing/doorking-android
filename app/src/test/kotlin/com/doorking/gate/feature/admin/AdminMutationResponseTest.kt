package com.doorking.gate.feature.admin

import com.doorking.gate.core.network.ApiClientFactory
import com.doorking.gate.core.network.AuthEventBus
import com.doorking.gate.core.network.DoorkingApi
import com.doorking.gate.core.network.ScheduleInputDto
import com.doorking.gate.fakes.FakeSessionStorage
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException

class AdminMutationResponseTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun newApi(): DoorkingApi {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val storage = FakeSessionStorage(initialServerUrl = baseUrl, initialToken = "dks_${"9".repeat(64)}")
        return ApiClientFactory.createApi(ApiClientFactory.createOkHttp(storage, AuthEventBus()), "$baseUrl/")
    }

    @Test
    fun saveBoardSettingsCheckedReturnsBodyOn200AndThrowsServerErrorOn4xx() = runTest {
        val api = newApi()
        GateResourcesRegistry.forGate("2145550100").settings.adoptSaveAnswer(
            com.doorking.gate.core.network.SettingsReply(revision = "s1"),
            "s1"
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"changedBlocks":[1,2]}""")
        )
        val okRes = saveBoardSettingsChecked(api, "2145550100", mapOf("displayName" to "Main Gate"), basedOn = "s1")
        assertTrue(okRes is ResourceSaveResult.Ok)
        assertEquals(listOf(1, 2), (okRes as ResourceSaveResult.Ok).data.changedBlocks)

        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"error":"Invalid relay timer"}""")
        )
        val failRes = saveBoardSettingsChecked(api, "2145550100", mapOf("relay1Time" to "999"), basedOn = "s1")
        assertTrue(failRes is ResourceSaveResult.Failed)
        assertEquals("Invalid relay timer", (failRes as ResourceSaveResult.Failed).message)
    }

    @Test
    fun saveScheduleCheckedPropagatesServerErrorForCreateAndUpdate() = runTest {
        val api = newApi()
        val input = ScheduleInputDto(
            days = listOf(1, 3, 5),
            time = "08:30",
            actions = listOf("transactions"),
            enabled = true
        )

        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"id":"sched-1","days":[1,3,5],"time":"08:30","actions":["transactions"],"enabled":true}""")
        )
        saveScheduleChecked(api, "2145550100", existingId = null, input = input)

        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"error":"Admin role required"}""")
        )
        val createErr = checkNotNull(
            runCatching {
                saveScheduleChecked(api, "2145550100", existingId = null, input = input)
            }.exceptionOrNull()
        ) { "Expected HttpException for 403 create response" }
        assertTrue(createErr is HttpException)
        assertEquals("Admin role required", ApiClientFactory.parseErrorMessage(createErr))

        server.enqueue(
            MockResponse()
                .setResponseCode(500)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"error":"Database unavailable"}""")
        )
        val updateErr = checkNotNull(
            runCatching {
                saveScheduleChecked(api, "2145550100", existingId = "sched-1", input = input)
            }.exceptionOrNull()
        ) { "Expected HttpException for 500 update response" }
        assertTrue(updateErr is HttpException)
        assertEquals("Database unavailable", ApiClientFactory.parseErrorMessage(updateErr))
    }
}

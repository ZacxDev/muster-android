package dev.zacx.muster.feature.push

import dev.zacx.muster.core.auth.DeviceRecord
import dev.zacx.muster.core.auth.PushStatus
import dev.zacx.muster.core.model.PushCapabilities
import dev.zacx.muster.core.net.DeviceApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class PushRegistrarTest {
    private val server = MockWebServer()
    private val token = "mdv_" + "T".repeat(43)
    private var forgot = 0
    private var forgotAlias: String? = null

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() = server.close()

    private fun paired(hosts: List<String> = listOf("push.example.test")) =
        DeviceRecord(origin = server.url("/").toString().trimEnd('/'), token = token, deviceId = 1, pushHosts = hosts)

    private fun registrar(store: InMemoryDeviceStore) =
        PushRegistrar(store, ::DeviceApi, onForget = { forgot++; forgotAlias = it.keyAlias }, io = Dispatchers.IO)

    private fun <T> assertNotNull(v: T?, why: () -> String): T = v ?: throw AssertionError(why())

    private fun json(code: Int, body: String) = MockResponse.Builder().code(code).body(body).build()

    @Test
    fun theHostCheckIsExact() {
        val hosts = listOf("push.example.test")
        assertEquals(PushHostCheck.Verdict.Ok, PushHostCheck.check("https://push.example.test/upAbC?up=1", hosts))
        assertEquals(PushHostCheck.Verdict.Ok, PushHostCheck.check("https://PUSH.example.test:443/upAbC", listOf("push.example.test.")))
        listOf(
            "https://ntfy.sh/upAbC", // ntfy's public default
            "https://evil.push.example.test/upAbC",
            "https://push.example.test.evil.test/upAbC",
            "http://push.example.test/upAbC",
            "https://push.example.test:8443/upAbC",
            "https://u@push.example.test/upAbC",
            "not a url",
        ).forEach { assertTrue(it, PushHostCheck.check(it, hosts) is PushHostCheck.Verdict.Mismatch) }
        assertTrue(PushHostCheck.check("https://push.example.test/upAbC", emptyList()) is PushHostCheck.Verdict.Mismatch)
    }

    /**
     * Placing a widget adds `status-v1` to the stored registration, removing
     * the last one takes it away, and nothing is sent when nothing changed.
     */
    @Test
    fun theSilentSignalIsAskedForOnlyWhileAWidgetIsPlaced() = runTest {
        var placed = false
        val store = InMemoryDeviceStore(
            paired().copy(
                pushStatus = PushStatus.REGISTERED, pushCapabilities = listOf("draft_media"),
                pushEndpoint = "https://push.example.test/up1", pushP256dh = "pk", pushAuth = "au",
            ),
        )
        val r = PushRegistrar(store, ::DeviceApi, capabilities = { PushCapabilities.advertised(placed, stateServed = true) }, io = Dispatchers.IO)
        assertEquals(PushRegistrar.Readvertise.CURRENT, r.readvertise())
        assertEquals(0, server.requestCount)
        for ((now, want) in listOf(true to """["draft_media","status-v1"]""", false to """["draft_media"]""")) {
            placed = now
            server.enqueue(json(200, "{}"))
            assertEquals(PushRegistrar.Readvertise.SENT, r.readvertise())
            assertTrue(want, "\"capabilities\":$want" in server.takeRequest().body!!.utf8())
            assertEquals(PushRegistrar.Readvertise.CURRENT, r.readvertise())
        }
        assertEquals(2, server.requestCount)
    }

    /**
     * A widget placed BEFORE its server was updated: the old server never hears
     * of the silent signal, and the config read that finds the new one asks for it.
     */
    @Test
    fun anUpdatedServerIsAskedForTheSilentSignalByTheReadThatFindsIt() = runTest {
        val store = InMemoryDeviceStore(
            paired().copy(
                pushStatus = PushStatus.REGISTERED, pushCapabilities = listOf("draft_media"), servesState = false,
                pushEndpoint = "https://push.example.test/up1", pushP256dh = "pk", pushAuth = "au",
            ),
        )
        val r = PushRegistrar(
            store, ::DeviceApi, capabilities = { PushCapabilities.advertised(widgetPlaced = true, stateServed = store.value.servesState == true) }, io = Dispatchers.IO,
        )
        assertEquals(PushRegistrar.Readvertise.CURRENT, r.readvertise())
        server.enqueue(json(200, """{"push":{"served":true,"vapid_public_key":"vk","hosts":["push.example.test"]},"features":{"push":true,"state":false}}"""))
        r.refreshConfig()
        assertEquals("nothing but the read", 1, server.requestCount)
        server.enqueue(json(200, """{"push":{"served":true,"vapid_public_key":"vk","hosts":["push.example.test"]},"features":{"push":true,"state":true}}"""))
        server.enqueue(json(200, "{}"))
        r.refreshConfig()
        assertEquals(3, server.requestCount)
        repeat(2) { server.takeRequest() }
        val put = server.takeRequest()
        assertEquals("PUT /api/device/push", put.method + " " + put.url.encodedPath)
        assertTrue(""""capabilities":["draft_media","status-v1"]""" in put.body!!.utf8())
        assertEquals(listOf("draft_media", "status-v1"), store.value.pushCapabilities)
    }

    /** What a server serves is kept for the widget, and goes with the pairing. */
    @Test
    fun whatTheServerAdvertisesIsRecorded() = runTest {
        val store = InMemoryDeviceStore(paired())
        server.enqueue(json(200, """{"features":{"push":false,"actions":true,"state":true,"chief_message":true}}"""))
        registrar(store).refreshConfig()
        assertEquals(listOf(true, true, true), store.value.run { listOf(servesState, servesActions, servesChiefMessage) })
        server.enqueue(json(200, """{"features":{"push":false}}"""))
        registrar(store).refreshConfig()
        assertEquals(listOf(false, false, false), store.value.run { listOf(servesState, servesActions, servesChiefMessage) })
        assertEquals(listOf(null, null, null), store.value.unpaired().run { listOf(servesState, servesActions, servesChiefMessage) })
    }

    /** The wrong distributor server: tell the user what to set, and do not register. */
    @Test
    fun aWrongPushHostIsNotRegistered() = runTest {
        val store = InMemoryDeviceStore(paired())
        val s = registrar(store).onNewEndpoint("https://ntfy.sh/upAbC", "pk", "au")
        assertEquals(PushStatus.HOST_MISMATCH, s)
        assertEquals(0, server.requestCount)
        assertTrue(store.value.pushNote!!.contains("https://push.example.test"))
    }

    @Test
    fun theOperatorsHostIsRegistered() = runTest {
        server.enqueue(json(200, """{"ok":true}"""))
        val store = InMemoryDeviceStore(paired())
        assertEquals(PushStatus.REGISTERED, registrar(store).onNewEndpoint("https://push.example.test/upAbC", "pk", "au"))
        val req = server.takeRequest()
        assertEquals("PUT /api/device/push", "${req.method} ${req.url.encodedPath}")
        assertEquals(PushStatus.REGISTERED, store.value.pushStatus)
    }

    /**
     * The registration says what this app can show, and the record keeps it
     * with the registration itself.
     */
    @Test
    fun theRegistrationAdvertisesWhatThisAppShows() = runTest {
        server.enqueue(json(200, """{"ok":true}"""))
        val store = InMemoryDeviceStore(paired())
        assertEquals(PushStatus.REGISTERED, registrar(store).onNewEndpoint("https://push.example.test/upAbC", "pk", "au"))
        val body = server.takeRequest().body!!.utf8()
        assertTrue(body, body.contains(""""capabilities":["draft_media"]"""))
        assertEquals(listOf("draft_media"), store.value.pushCapabilities)
        assertEquals(Triple("https://push.example.test/upAbC", "pk", "au"), Triple(store.value.pushEndpoint, store.value.pushP256dh, store.value.pushAuth))
        // Nothing to re-send: muster has this build's capabilities.
        assertEquals(PushRegistrar.Readvertise.CURRENT, registrar(store).readvertise())
        assertEquals(1, server.requestCount)
    }

    /**
     * An app updated to one that advertises more: on start it PUTs the
     * STORED registration with this build's capabilities — no distributor
     * needed — and a registration an older build made (none stored) asks for
     * the distributor instead.
     */
    @Test
    fun anUpdatedAppSendsItsCapabilitiesAgainOnStart() = runTest {
        val registered = paired().copy(
            pushStatus = PushStatus.REGISTERED, pushCapabilities = emptyList(),
            pushEndpoint = "https://push.example.test/upOld", pushP256dh = "pk0", pushAuth = "au0",
        )
        server.enqueue(json(200, """{"ok":true}"""))
        val store = InMemoryDeviceStore(registered)
        assertEquals(PushRegistrar.Readvertise.SENT, registrar(store).readvertise())
        val req = assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)) { "no PUT reached muster" }
        assertEquals("PUT /api/device/push", "${req.method} ${req.url.encodedPath}")
        val body = req.body!!.utf8()
        assertTrue(body, body.contains(""""endpoint":"https://push.example.test/upOld"""") && body.contains(""""capabilities":["draft_media"]"""))
        assertEquals(listOf("draft_media"), store.value.pushCapabilities)

        val olderBuild = InMemoryDeviceStore(registered.copy(pushEndpoint = null, pushP256dh = null, pushAuth = null))
        assertEquals(PushRegistrar.Readvertise.NEEDS_DISTRIBUTOR, registrar(olderBuild).readvertise())
        val notRegistered = InMemoryDeviceStore(registered.copy(pushStatus = PushStatus.REFUSED))
        assertEquals(PushRegistrar.Readvertise.CURRENT, registrar(notRegistered).readvertise())
        assertEquals(1, server.requestCount)

        server.enqueue(json(500, """{"error":"boom"}"""))
        val refused = InMemoryDeviceStore(registered)
        assertEquals(PushRegistrar.Readvertise.FAILED, registrar(refused).readvertise())
        assertEquals(emptyList<String>(), refused.value.pushCapabilities)
    }

    /** No public key set: the phone could not decrypt, so nothing is registered. */
    @Test
    fun anEndpointWithoutKeysIsRefused() = runTest {
        val store = InMemoryDeviceStore(paired())
        assertEquals(PushStatus.REFUSED, registrar(store).onNewEndpoint("https://push.example.test/upAbC", null, null))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun mustersRefusalIsShown() = runTest {
        server.enqueue(json(422, """{"error":"the push endpoint did not accept a test push (status 403)"}"""))
        val store = InMemoryDeviceStore(paired())
        assertEquals(PushStatus.REFUSED, registrar(store).onNewEndpoint("https://push.example.test/upAbC", "pk", "au"))
        assertTrue(store.value.pushNote!!.contains("did not accept a test push"))
    }

    @Test
    fun configRecordsHostsAndKeyAndAsksToRegister() = runTest {
        server.enqueue(json(200, """{"server_version":"x","push":{"served":true,"vapid_public_key":"BPk","hosts":["push.example.test"]},"pairing":{"pin_keys_allowed":false},"features":{"push":true,"actions":false}}"""))
        val store = InMemoryDeviceStore(paired(hosts = emptyList()))
        assertEquals(PushRegistrar.ConfigResult.Register("BPk"), registrar(store).refreshConfig())
        assertEquals(listOf("push.example.test"), store.value.pushHosts)
    }

    @Test
    fun aServerWithoutPushSaysSo() = runTest {
        server.enqueue(json(200, """{"push":{"served":false,"vapid_public_key":"","hosts":[]},"features":{"push":false}}"""))
        val store = InMemoryDeviceStore(paired())
        assertEquals(PushRegistrar.ConfigResult.NoPush, registrar(store).refreshConfig())
        assertEquals(PushStatus.SERVER_HAS_NO_PUSH, store.value.pushStatus)
    }

    /** muster ended the pairing (removed on Account → Devices, disabled, signed out everywhere). */
    @Test
    fun aRevokedDeviceForgetsItsPairingAndKey() = runTest {
        server.enqueue(json(401, """{"error":"this route takes a paired device credential (mdv_…)"}"""))
        val store = InMemoryDeviceStore(paired().copy(keyKind = "biometric", keyAlias = "muster-stepup-old"))
        assertEquals(PushRegistrar.ConfigResult.Revoked, registrar(store).refreshConfig())
        assertNull(store.value.token)
        assertNull(store.value.keyKind)
        assertEquals(1, forgot)
        assertEquals("the forgotten pairing's own key is deleted", "muster-stepup-old", forgotAlias)
    }

    /** A proxy's or a bare 401 is an error, not a revocation: the pairing stays. */
    @Test
    fun aForeign401KeepsThePairing() = runTest {
        server.enqueue(MockResponse.Builder().code(401).body("<h1>401 Authorization Required</h1>").build())
        val store = InMemoryDeviceStore(paired().copy(keyKind = "biometric"))
        val r = registrar(store).refreshConfig()
        assertTrue("got $r", r is PushRegistrar.ConfigResult.Failed)
        assertEquals(token, store.value.token)
        assertEquals(0, forgot)
    }
}

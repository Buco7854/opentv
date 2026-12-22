package com.buco7854.opentv.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ServerConfigTest {
    @Test
    fun defaultsAreSafeAndNormalized() {
        val config = ServerConfig.fromEnv(
            mapOf("OPENTV_AUTH_ENCRYPTION_KEY" to "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="),
        )

        assertEquals(8080, config.port)
        assertEquals(50, config.pageSize)
        assertEquals(1, config.fallbackProviderConnections)
        assertTrue(config.dataDir.isAbsolute)
    }

    @Test
    fun invalidNumbersFailFast() {
        assertFailsWith<IllegalArgumentException> {
            ServerConfig.fromEnv(mapOf("PORT" to "70000"))
        }
        assertFailsWith<IllegalArgumentException> {
            ServerConfig.fromEnv(mapOf("OPENTV_PAGE_SIZE" to "many"))
        }
    }

    @Test
    fun providerHostGroupsComeOnlyFromTheExplicitVariable() {
        val key = "OPENTV_AUTH_ENCRYPTION_KEY" to "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        val unset = ServerConfig.fromEnv(mapOf(key))
        assertEquals("cdn.example", unset.providerHostGroups.keyOf("cdn.example"))

        val grouped = ServerConfig.fromEnv(
            mapOf(key, "OPENTV_PROVIDER_HOST_GROUPS" to "panel.example,cdn.example"),
        ).providerHostGroups
        assertEquals(grouped.keyOf("panel.example"), grouped.keyOf("cdn.example"))
        assertEquals("other.example", grouped.keyOf("other.example"))

        assertFailsWith<IllegalArgumentException> {
            ServerConfig.fromEnv(mapOf(key, "OPENTV_PROVIDER_HOST_GROUPS" to "panel.example"))
        }
    }

    @Test
    fun legacyConnectionVariableHasActionableFailure() {
        val error = assertFailsWith<IllegalArgumentException> {
            ServerConfig.fromEnv(mapOf("OPENTV_REMUX_CONNECTIONS" to "2"))
        }
        assertTrue("OPENTV_PROVIDER_CONNECTIONS" in error.message.orEmpty())
    }
}

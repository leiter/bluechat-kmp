package com.bluechat.data.ble

import kotlinx.serialization.json.Json
import platform.Foundation.NSUserDefaults

/**
 * [LinkMemory] in `NSUserDefaults`: one JSON map of transport id (the central's CoreBluetooth
 * UUID) to [RememberedLink]. It holds only public keys and names, and only for links that are
 * up. Main thread only, like the server core that writes it.
 */
internal class IosLinkMemory(
    private val defaults: NSUserDefaults = NSUserDefaults.standardUserDefaults,
) : LinkMemory {

    override fun remember(transportId: String, link: RememberedLink) = write(recall() + (transportId to link))

    override fun forget(transportId: String) {
        val links = recall()
        if (transportId in links) write(links - transportId)
    }

    override fun forgetAll() = defaults.removeObjectForKey(KEY)

    override fun recall(): Map<String, RememberedLink> {
        val stored = defaults.stringForKey(KEY) ?: return emptyMap()
        return runCatching { json.decodeFromString<Map<String, RememberedLink>>(stored) }.getOrDefault(emptyMap())
    }

    private fun write(links: Map<String, RememberedLink>) {
        if (links.isEmpty()) defaults.removeObjectForKey(KEY) else defaults.setObject(json.encodeToString(links), forKey = KEY)
    }

    private companion object {
        const val KEY = "server_links"
        val json = Json { ignoreUnknownKeys = true }
    }
}

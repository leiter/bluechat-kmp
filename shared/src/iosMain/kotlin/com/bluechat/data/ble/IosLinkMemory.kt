package com.bluechat.data.ble

import com.bluechat.data.identity.KeychainItem
import com.bluechat.data.identity.SecretSlot
import kotlinx.serialization.json.Json
import platform.Foundation.NSUserDefaults

/**
 * [LinkMemory] in the Keychain: one JSON map of transport id (the central's CoreBluetooth
 * UUID) to [RememberedLink], only for links that are up. Since F1 a sealed link's entry holds
 * its session keys, so it is kept like the identity key (after first unlock, this device only)
 * rather than in `NSUserDefaults`, where it used to be. Main thread only, like the server core
 * that writes it.
 */
internal class IosLinkMemory(
    private val item: SecretSlot = KeychainItem(service = "com.bluechat.links", account = "server"),
) : LinkMemory {

    init {
        // Where it was kept before F1; nothing there is worth carrying over.
        NSUserDefaults.standardUserDefaults.removeObjectForKey(LEGACY_DEFAULTS_KEY)
    }

    override fun remember(transportId: String, link: RememberedLink) = write(recall() + (transportId to link))

    override fun forget(transportId: String) {
        val links = recall()
        if (transportId in links) write(links - transportId)
    }

    override fun forgetAll() = item.delete()

    override fun recall(): Map<String, RememberedLink> {
        val stored = runCatching { item.load() }
            .onFailure { bleLog("Server", "remembered links unreadable: ${it.message}") }
            .getOrNull() ?: return emptyMap()
        return runCatching { json.decodeFromString<Map<String, RememberedLink>>(stored.decodeToString()) }
            .getOrDefault(emptyMap())
    }

    private fun write(links: Map<String, RememberedLink>) {
        if (links.isEmpty()) return item.delete()
        // A failed write loses only the ability to resume after a relaunch, never a message.
        runCatching { item.save(json.encodeToString(links).encodeToByteArray()) }
            .onFailure { bleLog("Server", "could not remember links: ${it.message}") }
    }

    private companion object {
        const val LEGACY_DEFAULTS_KEY = "server_links"
        val json = Json { ignoreUnknownKeys = true }
    }
}

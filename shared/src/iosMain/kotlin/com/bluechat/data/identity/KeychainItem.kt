package com.bluechat.data.identity

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.create
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import platform.posix.memcpy

/**
 * One stored secret. [KeychainItem] in the app; an in-memory one in tests, because a test
 * process on the simulator has no Keychain (`errSecNotAvailable`).
 */
internal interface SecretSlot {
    fun load(): ByteArray?
    fun save(value: ByteArray)
    fun delete()
}

/**
 * One generic-password item in the Keychain, readable after the first unlock -- the app runs
 * Bluetooth in the background -- and **this device only**, so no backup carries it elsewhere.
 * An item outlives the app: it survives an uninstall.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class KeychainItem(private val service: String, private val account: String) : SecretSlot {

    override fun load(): ByteArray? = memScoped {
        val query = query { dict ->
            CFDictionaryAddValue(dict, kSecReturnData, kCFBooleanTrue)
            CFDictionaryAddValue(dict, kSecMatchLimit, kSecMatchLimitOne)
        }
        val result = alloc<CFTypeRefVar>()
        val status = SecItemCopyMatching(query, result.ptr)
        CFRelease(query)
        when (status) {
            errSecSuccess -> (CFBridgingRelease(result.value) as NSData).toByteArray()
            errSecItemNotFound -> null
            else -> error("Keychain read failed: $status")
        }
    }

    override fun save(value: ByteArray) {
        // Replace, never add a second item: a stale one would win on the next read.
        delete()
        val data = CFBridgingRetain(value.toNSData())
        val item = query { dict ->
            CFDictionaryAddValue(dict, kSecValueData, data)
            CFDictionaryAddValue(dict, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
        }
        val status = SecItemAdd(item, null)
        CFRelease(item)
        data?.let(::CFRelease)
        check(status == errSecSuccess) { "Keychain write failed: $status" }
    }

    override fun delete() {
        val query = query {}
        SecItemDelete(query)
        CFRelease(query)
    }

    /** The item's address (class, service, account) plus whatever [extra] adds. Caller releases it. */
    private fun query(extra: (CFMutableDictionaryRef?) -> Unit): CFMutableDictionaryRef? {
        val dict = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        val service: CFTypeRef? = CFBridgingRetain(service)
        val account: CFTypeRef? = CFBridgingRetain(account)
        CFDictionaryAddValue(dict, kSecClass, kSecClassGenericPassword)
        CFDictionaryAddValue(dict, kSecAttrService, service)
        CFDictionaryAddValue(dict, kSecAttrAccount, account)
        // The dictionary retained them.
        service?.let(::CFRelease)
        account?.let(::CFRelease)
        extra(dict)
        return dict
    }

    private fun ByteArray.toNSData(): NSData = usePinned {
        NSData.create(bytes = it.addressOf(0), length = size.toULong())
    }

    private fun NSData.toByteArray(): ByteArray {
        val out = ByteArray(length.toInt())
        if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
        return out
    }
}

package com.bluechat.di

import com.bluechat.data.ble.IosBlePeripheralServer
import com.bluechat.data.ble.IosBluetoothRadio
import com.bluechat.domain.repository.BluetoothRadio
import com.bluechat.data.db.getDatabaseBuilder
import com.bluechat.data.identity.IosIdentityKeyStore
import com.bluechat.data.preferences.IosAppPreferences
import com.bluechat.domain.identity.IdentityKeyStore
import com.bluechat.domain.notification.IosAppBadge
import com.bluechat.domain.notification.IosMessageNotifier
import com.bluechat.domain.notification.MessageNotifier
import com.bluechat.domain.notification.NotificationReplies
import com.bluechat.domain.repository.AppPreferences
import com.bluechat.domain.repository.BlePeripheralServer
import com.bluechat.data.system.IosAppRestarter
import com.bluechat.domain.repository.AppRestarter
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.bind
import org.koin.dsl.module

val iosModule = module {
    single { getDatabaseBuilder() }
    singleOf(::IosAppPreferences) bind AppPreferences::class
    singleOf(::IosAppRestarter) bind AppRestarter::class
    singleOf(::IosIdentityKeyStore) bind IdentityKeyStore::class
    singleOf(::IosBluetoothRadio) bind BluetoothRadio::class
    singleOf(::IosBlePeripheralServer) bind BlePeripheralServer::class
    single<MessageNotifier> { IosMessageNotifier(get(), lazy { get<NotificationReplies>() }) }
    singleOf(::IosAppBadge)
}

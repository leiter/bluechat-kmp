package com.bluechat.di

import com.bluechat.data.ble.AndroidBlePeripheralServer
import com.bluechat.data.ble.AndroidBluetoothRadio
import com.bluechat.domain.repository.BluetoothRadio
import com.bluechat.data.db.getDatabaseBuilder
import com.bluechat.data.identity.AndroidIdentityKeyStore
import com.bluechat.data.preferences.AndroidAppPreferences
import com.bluechat.domain.identity.IdentityKeyStore
import com.bluechat.data.system.AndroidAppRestarter
import com.bluechat.domain.notification.AndroidMessageNotifier
import com.bluechat.domain.repository.AppRestarter
import com.bluechat.domain.notification.MessageNotifier
import com.bluechat.domain.repository.AppPreferences
import com.bluechat.domain.repository.BlePeripheralServer
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.bind
import org.koin.dsl.module

val androidModule = module {
    single { getDatabaseBuilder(get()) }
    singleOf(::AndroidBluetoothRadio) bind BluetoothRadio::class
    singleOf(::AndroidBlePeripheralServer) bind BlePeripheralServer::class
    singleOf(::AndroidAppPreferences) bind AppPreferences::class
    singleOf(::AndroidIdentityKeyStore) bind IdentityKeyStore::class
    singleOf(::AndroidMessageNotifier) bind MessageNotifier::class
    single<AppRestarter> { AndroidAppRestarter(get()) }
}

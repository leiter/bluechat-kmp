package com.bluechat.domain.model

/**
 * Whether this phone's Bluetooth can be used at all: the one answer every part of the app
 * reads ([com.bluechat.domain.repository.BluetoothRadio]), instead of each part inferring it
 * from its own failures.
 */
enum class RadioState {
    /** Not known yet (iOS, before CoreBluetooth reports), or passing (resetting). Not a problem. */
    Unknown,
    On,
    Off,
    Unauthorized,
    Unsupported,
    ;

    /** Bluetooth cannot be used, for a reason the user has to fix (or cannot). */
    val isProblem: Boolean get() = this == Off || this == Unauthorized || this == Unsupported

    /** What to tell the user, the same everywhere; `null` when there is nothing to say. */
    val problem: String?
        get() = when (this) {
            Off -> "Bluetooth is off. Turn it on to chat with people nearby."
            Unauthorized -> "Bluechat is not allowed to use Bluetooth. Allow it in the system settings."
            Unsupported -> "This device does not support Bluetooth Low Energy."
            Unknown, On -> null
        }
}

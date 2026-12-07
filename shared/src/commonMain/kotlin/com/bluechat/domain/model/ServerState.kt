package com.bluechat.domain.model

enum class ServerState {
    Idle,
    Advertising,

    /**
     * The user wants the server, but the radio is off (or not allowed). It comes up by itself
     * when the radio does; [com.bluechat.domain.repository.BluetoothRadio] says why it waits.
     */
    WaitingForBluetooth,
    Error,
    ;

    /** Wanted by the user: running, or about to run again. What "Stop Server" applies to. */
    val isWanted: Boolean get() = this == Advertising || this == WaitingForBluetooth
}

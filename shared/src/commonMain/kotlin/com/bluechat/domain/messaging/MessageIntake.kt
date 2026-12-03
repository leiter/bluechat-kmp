package com.bluechat.domain.messaging

import kotlinx.coroutines.flow.StateFlow

/**
 * What the screens may know about inbound message processing: whether it has failed.
 * [IncomingMessageCoordinator] implements it; a screen depends on this, not on the coordinator,
 * so it can be tested without the coordinator's seven collaborators.
 */
interface MessageIntake {
    /** The most recent failure to process an inbound message, or `null`. */
    val lastError: StateFlow<String?>
}

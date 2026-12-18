package org.phoenicx.nova.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** No user data. Home fetches from the active account after an asynchronous stop commits. */
internal object ResumeRefresh {
    private val counter = MutableStateFlow(0L)
    val revision = counter.asStateFlow()
    fun saved() = counter.update { it + 1 }
}

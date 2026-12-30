package dev.otherworld.shoppinglist.data.prefs

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The lists this user shares their scan corrections with, and takes the others' from. None until
 * they turn it on for one. It's this phone's own choice, so nobody else's is ever changed by it.
 */
@Singleton
class CorrectionSharing @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("correction_sharing", Context.MODE_PRIVATE)

    private val _lists = MutableStateFlow(
        prefs.getStringSet(KEY, emptySet()).orEmpty().mapNotNull(String::toLongOrNull).toSet(),
    )
    val lists: StateFlow<Set<Long>> = _lists.asStateFlow()

    @Synchronized
    fun set(listId: Long, on: Boolean) = save(if (on) _lists.value + listId else _lists.value - listId)

    /** Follows a list made on this phone to its server id. */
    @Synchronized
    fun remapList(oldId: Long, newId: Long) {
        if (oldId in _lists.value) save(_lists.value - oldId + newId)
    }

    /** On logout: the ids are that account's. */
    @Synchronized
    fun clear() = save(emptySet())

    private fun save(lists: Set<Long>) {
        _lists.value = lists
        prefs.edit().putStringSet(KEY, lists.map(Long::toString).toSet()).apply()
    }

    private companion object {
        const val KEY = "lists"
    }
}

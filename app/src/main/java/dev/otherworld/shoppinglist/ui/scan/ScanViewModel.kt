package dev.otherworld.shoppinglist.ui.scan

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.otherworld.shoppinglist.R
import dev.otherworld.shoppinglist.data.auth.CredentialStore
import dev.otherworld.shoppinglist.data.auth.LocalMode
import dev.otherworld.shoppinglist.data.guest.GuestRepository
import dev.otherworld.shoppinglist.data.local.GuestShareState
import dev.otherworld.shoppinglist.data.ocr.ListReader
import dev.otherworld.shoppinglist.data.photo.PhotoProcessor
import dev.otherworld.shoppinglist.data.repo.ItemAdder
import dev.otherworld.shoppinglist.data.repo.ListRepository
import dev.otherworld.shoppinglist.domain.model.ShoppingListModel
import dev.otherworld.shoppinglist.domain.ocr.OpenChoice
import dev.otherworld.shoppinglist.domain.ocr.ScannedLine
import dev.otherworld.shoppinglist.domain.ocr.choose
import dev.otherworld.shoppinglist.domain.ocr.openChoices
import dev.otherworld.shoppinglist.domain.text.SmartInput
import dev.otherworld.shoppinglist.ui.common.UiText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject

/** Where scanned items can go. */
data class ScanTargets(
    /** Lists this user can add to, A to Z. */
    val lists: List<ShoppingListModel> = emptyList(),
    /** Logged in, or using the app without an account. */
    val canCreate: Boolean = false,
)

data class ScanUiState(
    /** The photo being read or checked; null until there is one. */
    val photo: Uri? = null,
    val reading: Boolean = false,
    /** What was read, as the user has it now; null until the photo has been read. */
    val text: String? = null,
    /** The lines as they were read, with what else each might say. */
    val scanned: List<ScannedLine> = emptyList(),
    val adding: Boolean = false,
    val error: UiText? = null,
    /** Set once the items are on a list, for the screen to say so and close. */
    val added: ScanAdded? = null,
) {
    /** What to offer under the text. */
    val choices: List<OpenChoice> get() = openChoices(text.orEmpty(), scanned)

    val itemCount: Int get() = SmartInput.splitLines(text.orEmpty()).size
}

data class ScanAdded(val count: Int, val listTitle: String)

/** The lists that can be added to: the ones shown on the lists screen, less any that are view only. */
internal fun scanTargetLists(
    lists: List<ShoppingListModel>,
    loggedIn: Boolean,
    deadShares: Set<Long>,
): List<ShoppingListModel> = lists.filter { list ->
    list.canWrite && if (list.isGuest) list.guestShareId !in deadShares else loggedIn || list.isLocal
}

@HiltViewModel
class ScanViewModel @Inject constructor(
    private val reader: ListReader,
    private val photos: PhotoProcessor,
    private val adder: ItemAdder,
    lists: ListRepository,
    guests: GuestRepository,
    credentialStore: CredentialStore,
    localMode: LocalMode,
    private val saved: SavedStateHandle,
) : ViewModel() {

    /** The list the scan was started from, or 0 from the lists screen. */
    val startListId: Long = saved.get<Long>("listId") ?: 0L

    val targets: StateFlow<ScanTargets?> = combine(
        lists.observeLists(), guests.observeShares(), credentialStore.accountFlow, localMode.enabled,
    ) { all, shares, account, local ->
        val dead = shares.filter { it.state == GuestShareState.DEAD }.map { it.id }.toSet()
        val collator = java.text.Collator.getInstance(Locale.getDefault())
        ScanTargets(
            lists = scanTargetLists(all, loggedIn = account != null, deadShares = dead)
                .sortedWith { a, b -> collator.compare(a.title, b.title) },
            canCreate = account != null || local,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    // Kept over the app being closed in the background, so checked text isn't lost.
    private val _state = MutableStateFlow(ScanUiState(photo = saved[KEY_PHOTO], text = saved[KEY_TEXT], scanned = savedLines()))
    val state: StateFlow<ScanUiState> = _state.asStateFlow()

    private var reading: Job? = null

    init {
        // Closed part way through reading: start on the photo again.
        val photo = _state.value.photo
        if (photo != null && _state.value.text == null) read(photo)
    }

    fun newCameraTarget(): Uri = photos.newCameraTarget()

    fun cameraCancelled(target: Uri) = photos.discard(target)

    fun read(photo: Uri) {
        reading?.cancel()
        _state.value.photo?.takeIf { it != photo }?.let(photos::discard)
        saved[KEY_PHOTO] = photo
        saved[KEY_TEXT] = null
        _state.value = ScanUiState(photo = photo, reading = true)
        reading = viewModelScope.launch {
            try {
                val lines = reader.read(photo)
                if (lines.isEmpty()) giveUp(photo, R.string.scan_nothing_found) else {
                    saved[KEY_SCANNED] = ArrayList(lines.map { it.choices.joinToString("\n") })
                    setText(lines.joinToString("\n") { it.text })
                    _state.update { it.copy(reading = false, scanned = lines) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                giveUp(photo, R.string.scan_failed)
            }
        }
    }

    private fun giveUp(photo: Uri, reason: Int) {
        photos.discard(photo)
        saved[KEY_PHOTO] = null
        _state.value = ScanUiState(error = UiText(reason))
    }

    fun setText(text: String) {
        saved[KEY_TEXT] = text
        _state.update { it.copy(text = text) }
    }

    fun choose(choice: OpenChoice, pick: String) = setText(choose(_state.value.text.orEmpty(), choice, pick))

    private fun savedLines(): List<ScannedLine> =
        saved.get<ArrayList<String>>(KEY_SCANNED).orEmpty().map { it.split('\n') }.map { ScannedLine(it.first(), it.drop(1)) }

    /** Back to choosing a photo. */
    fun startOver() {
        reading?.cancel()
        _state.value.photo?.let(photos::discard)
        saved[KEY_PHOTO] = null
        saved[KEY_TEXT] = null
        _state.value = ScanUiState()
    }

    fun addTo(list: ShoppingListModel) = add(list.title) { adder.addToList(list.id, it) }

    fun addToNew(title: String) = add(title) {
        adder.addToNewList(title, it)
        true
    }

    private fun add(title: String, action: suspend (List<String>) -> Boolean) {
        val lines = SmartInput.splitLines(_state.value.text.orEmpty())
        if (lines.isEmpty() || _state.value.adding) return
        _state.update { it.copy(adding = true, error = null) }
        viewModelScope.launch {
            // Leaving the screen half way mustn't lose it.
            val done = withContext(NonCancellable) { action(lines) }
            _state.update {
                if (done) it.copy(added = ScanAdded(lines.size, title)) else it.copy(adding = false, error = UiText(R.string.scan_list_gone))
            }
        }
    }

    override fun onCleared() {
        _state.value.photo?.let(photos::discard)
    }

    private companion object {
        const val KEY_PHOTO = "photo"
        const val KEY_TEXT = "text"
        const val KEY_SCANNED = "scanned"
    }
}

package dev.otherworld.shoppinglist.data.repo

import dev.otherworld.shoppinglist.data.local.AppDatabase
import dev.otherworld.shoppinglist.data.local.MutationEntity
import dev.otherworld.shoppinglist.data.prefs.CorrectionSharing
import dev.otherworld.shoppinglist.data.remote.OcsService
import dev.otherworld.shoppinglist.data.remote.dto.SaveCorrectionsRequest
import dev.otherworld.shoppinglist.data.sync.MutationEntities
import dev.otherworld.shoppinglist.data.sync.MutationTypes
import dev.otherworld.shoppinglist.domain.scan.Correction
import dev.otherworld.shoppinglist.domain.scan.ScanRow
import dev.otherworld.shoppinglist.domain.scan.correctionChanges
import dev.otherworld.shoppinglist.domain.text.SmartInput
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The corrections kept with a list on the server, by everyone on it who shares theirs. Used only
 * for lists the user has turned that on for (see [CorrectionSharing]).
 */
@Singleton
class SharedCorrections @Inject constructor(
    private val service: OcsService,
    db: AppDatabase,
    private val sharing: CorrectionSharing,
    private val smartInput: SmartInput,
    private val json: Json,
) {
    private val mutationDao = db.mutationDao()

    /** Newest first; none for a list that isn't shared with, or that the server hasn't got yet. */
    suspend fun of(listId: Long): List<Correction> =
        if (listId <= 0 || listId !in sharing.lists.value) emptyList() else service.getScanCorrections(listId).ocs.data

    /**
     * Queues what [rows] have changed in [known], the list's corrections as they were last seen.
     * Call it in the transaction that adds the rows, so a new list still has the id it's queued
     * under. The caller asks for the sync.
     */
    suspend fun share(listId: Long, known: List<Correction>, rows: List<ScanRow>) {
        if (listId !in sharing.lists.value) return
        val changes = correctionChanges(known, rows, smartInput)
        if (changes.learnt.isEmpty() && changes.forgotten.isEmpty()) return
        mutationDao.insert(
            MutationEntity(
                entity = MutationEntities.LIST,
                type = MutationTypes.SHARE_CORRECTIONS,
                targetId = listId,
                listId = listId,
                payload = json.encodeToString(SaveCorrectionsRequest(changes.learnt, changes.forgotten)),
            ),
        )
    }

    /** Forgets the list's corrections for everyone on it. Not queued, as they're asked to confirm it. */
    suspend fun clear(listId: Long) = service.clearScanCorrections(listId)
}

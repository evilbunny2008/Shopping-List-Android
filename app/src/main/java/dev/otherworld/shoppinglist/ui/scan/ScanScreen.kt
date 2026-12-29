package dev.otherworld.shoppinglist.ui.scan

import android.content.ActivityNotFoundException
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import dev.otherworld.shoppinglist.R
import dev.otherworld.shoppinglist.data.photo.ItemPhotoUrls
import dev.otherworld.shoppinglist.domain.ocr.OpenChoice
import dev.otherworld.shoppinglist.ui.common.asString
import dev.otherworld.shoppinglist.ui.items.PhotoViewer
import dev.otherworld.shoppinglist.ui.lists.defaultListName
import java.time.LocalDate
import java.util.Locale

/** Turns a photo of a list into items: take or choose one, check what was read, pick where it goes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanScreen(onClose: () -> Unit, viewModel: ScanViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val targets by viewModel.targets.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(state.added) {
        state.added?.let {
            // A toast, as it has to outlive this screen.
            val message = context.resources.getQuantityString(R.plurals.scan_added, it.count, it.count, it.listTitle)
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            onClose()
        }
    }

    // Saved, since the camera app can outlive this process.
    var cameraTarget by rememberSaveable { mutableStateOf<Uri?>(null) }
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        cameraTarget?.let { if (taken) viewModel.read(it) else viewModel.cameraCancelled(it) }
        cameraTarget = null
    }
    val pickPicture = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { picked ->
        if (picked != null) viewModel.read(picked)
    }
    val noCamera = stringResource(R.string.error_no_camera)

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                title = { Text(stringResource(R.string.scan_title)) },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .widthIn(max = 680.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                state.error?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error) }
                val photo = state.photo
                val text = state.text
                if (photo == null) {
                    ChoosePhoto(
                        onTake = {
                            val target = viewModel.newCameraTarget()
                            cameraTarget = target
                            try {
                                takePicture.launch(target)
                            } catch (e: ActivityNotFoundException) {
                                viewModel.cameraCancelled(target)
                                cameraTarget = null
                                Toast.makeText(context, noCamera, Toast.LENGTH_SHORT).show()
                            }
                        },
                        onChoose = {
                            pickPicture.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                    )
                } else {
                    ScannedPhoto(photo)
                    if (text == null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator()
                            Text(stringResource(R.string.scan_reading))
                        }
                    } else {
                        CheckItems(text, onTextChange = viewModel::setText)
                        Suggestions(state.choices, onChoose = viewModel::choose)
                        targets?.let {
                            ChooseTarget(
                                targets = it,
                                startListId = viewModel.startListId,
                                itemCount = state.itemCount,
                                busy = state.adding,
                                onAddToNew = viewModel::addToNew,
                                onAddTo = viewModel::addTo,
                            )
                        }
                    }
                    TextButton(onClick = viewModel::startOver, enabled = !state.adding) {
                        Text(stringResource(R.string.scan_another))
                    }
                }
            }
        }
    }
}

@Composable
private fun ChoosePhoto(onTake: () -> Unit, onChoose: () -> Unit) {
    Text(stringResource(R.string.scan_intro))
    Text(stringResource(R.string.scan_tip), color = MaterialTheme.colorScheme.onSurfaceVariant)
    Button(onClick = onTake, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.photo_take)) }
    OutlinedButton(onClick = onChoose, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.photo_choose)) }
}

/** The photo above the text, to check one against the other. A tap shows it full screen. */
@Composable
private fun ScannedPhoto(photo: Uri) {
    var viewing by remember { mutableStateOf(false) }
    AsyncImage(
        model = photo,
        contentDescription = stringResource(R.string.scan_photo),
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 280.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable { viewing = true },
    )
    if (viewing) {
        PhotoViewer(ItemPhotoUrls(thumbnail = photo.toString(), full = photo.toString()), onDismiss = { viewing = false })
    }
}

@Composable
private fun CheckItems(text: String, onTextChange: (String) -> Unit) {
    OutlinedTextField(
        value = text,
        onValueChange = onTextChange,
        label = { Text(stringResource(R.string.scan_items_label)) },
        supportingText = { Text(stringResource(R.string.scan_check)) },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** For each line that may be a known item, what was read and what it might be, to pick from. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Suggestions(choices: List<OpenChoice>, onChoose: (OpenChoice, String) -> Unit) {
    if (choices.isEmpty()) return
    Column {
        Text(
            stringResource(R.string.scan_did_you_mean),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.semantics { heading() },
        )
        choices.forEach { choice ->
            FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                choice.line.choices.forEach { option ->
                    FilterChip(
                        selected = option == choice.chosen,
                        onClick = { onChoose(choice, option) },
                        label = { Text(option) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ChooseTarget(
    targets: ScanTargets,
    startListId: Long,
    itemCount: Int,
    busy: Boolean,
    onAddToNew: (String) -> Unit,
    onAddTo: (dev.otherworld.shoppinglist.domain.model.ShoppingListModel) -> Unit,
) {
    var chosenId by rememberSaveable { mutableLongStateOf(startListId) }
    // From inside a list, that list is what's wanted; from the lists screen, usually a new one.
    var useNew by rememberSaveable { mutableStateOf(startListId == 0L) }
    var name by rememberSaveable { mutableStateOf("") }
    val chosen = targets.lists.firstOrNull { it.id == chosenId }
    val toNew = targets.canCreate && (useNew || targets.lists.isEmpty())
    val blankName = remember { defaultListName(LocalDate.now(), Locale.getDefault()) }

    Column(Modifier.selectableGroup()) {
        if (targets.canCreate) {
            TargetOption(stringResource(R.string.scan_new_list), selected = toNew, onClick = { useNew = true })
            if (toNew) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.dialog_list_name_label)) },
                    supportingText = if (name.isBlank()) {
                        { Text(stringResource(R.string.field_blank_name, blankName)) }
                    } else {
                        null
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(start = 48.dp),
                )
            }
        }
        if (targets.lists.isNotEmpty()) {
            TargetOption(stringResource(R.string.scan_existing_list), selected = !toNew, onClick = { useNew = false })
            if (!toNew) {
                var open by remember { mutableStateOf(false) }
                Box(Modifier.padding(start = 48.dp)) {
                    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            chosen?.title ?: stringResource(R.string.scan_choose_list),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.Start,
                        )
                        Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                    }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        targets.lists.forEach { list ->
                            DropdownMenuItem(text = { Text(list.title) }, onClick = { open = false; chosenId = list.id })
                        }
                    }
                }
            }
        }
    }
    Button(
        onClick = { if (toNew) onAddToNew(name.trim().ifEmpty { blankName }) else chosen?.let(onAddTo) },
        enabled = itemCount > 0 && !busy && (toNew || chosen != null),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(pluralStringResource(R.plurals.scan_add, itemCount, itemCount))
    }
}

@Composable
private fun TargetOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 8.dp),
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(horizontal = 12.dp))
        Text(label)
    }
}

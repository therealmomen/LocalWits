package com.localmind.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.localmind.app.R
import com.localmind.app.catalog.ModelCatalog
import com.localmind.app.model.ModelLibrary
import com.localmind.app.model.StoragePlace
import com.localmind.app.model.formatBytes
import com.localmind.app.ui.components.cardItemColors
import com.localmind.data.hub.HubAccount
import com.localmind.data.hub.HubException
import com.localmind.data.hub.HuggingFace
import com.localmind.data.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject

@HiltViewModel
class AccountViewModel @Inject constructor(
    private val account: HubAccount,
    private val hub: HuggingFace,
    private val catalog: ModelCatalog,
    private val settings: SettingsRepository,
    library: ModelLibrary,
) : ViewModel() {
    enum class SignIn { IDLE, CHECKING, WRONG, OFFLINE }

    private val _signIn = MutableStateFlow(SignIn.IDLE)

    val user: StateFlow<String?> = account.user
    val signIn: StateFlow<SignIn> = _signIn.asStateFlow()
    val places: StateFlow<List<StoragePlace>> = flow { emit(library.places()) }.flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), emptyList())
    val folder: StateFlow<String?> = settings.modelFolder.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun signIn(token: String) {
        if (_signIn.value == SignIn.CHECKING) return
        _signIn.value = SignIn.CHECKING
        viewModelScope.launch {
            _signIn.value = try {
                val user = hub.userOf(token)
                withContext(Dispatchers.IO) { account.signIn(token, user) }
                catalog.accountChanged()
                SignIn.IDLE
            } catch (e: HubException) {
                if (e.status in 400..403) SignIn.WRONG else SignIn.OFFLINE
            } catch (_: IOException) {
                SignIn.OFFLINE
            }
        }
    }

    fun forgetError() {
        if (_signIn.value != SignIn.CHECKING) _signIn.value = SignIn.IDLE
    }

    fun signOut() = account.signOut()

    fun setFolder(path: String?) {
        viewModelScope.launch { settings.setModelFolder(path) }
    }
}

@Composable
internal fun AccountSection(viewModel: AccountViewModel = hiltViewModel()) {
    val user by viewModel.user.collectAsStateWithLifecycle()
    var asking by rememberSaveable { mutableStateOf(false) }
    SectionTitle(R.string.account)
    SegmentedListItem(
        shapes = ListItemDefaults.segmentedShapes(0, 1),
        colors = cardItemColors(),
        trailingContent = {
            if (user == null) {
                TextButton(onClick = { asking = true }) { Text(stringResource(R.string.sign_in)) }
            } else {
                TextButton(onClick = viewModel::signOut) { Text(stringResource(R.string.sign_out)) }
            }
        },
    ) { Text(user?.let { stringResource(R.string.signed_in_as, it) } ?: stringResource(R.string.account_none)) }

    if (asking && user == null) {
        TokenDialog(viewModel) {
            asking = false
            viewModel.forgetError()
        }
    }
}

@Composable
private fun TokenDialog(viewModel: AccountViewModel, onDismiss: () -> Unit) {
    val state by viewModel.signIn.collectAsStateWithLifecycle()
    val links = LocalUriHandler.current
    var token by remember { mutableStateOf("") } // not saveable, so that it is written nowhere
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.account)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.token_body))
                TextButton(onClick = { links.openUri("${HuggingFace.HOST}/settings/tokens/new?tokenType=read") }) {
                    Text(stringResource(R.string.create_token))
                }
                val error = when (state) {
                    AccountViewModel.SignIn.WRONG -> R.string.token_wrong
                    AccountViewModel.SignIn.OFFLINE -> R.string.catalog_offline
                    else -> null
                }
                OutlinedTextField(
                    value = token,
                    onValueChange = {
                        token = it.trim()
                        viewModel.forgetError()
                    },
                    label = { Text(stringResource(R.string.token)) },
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(stringResource(it)) } },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { viewModel.signIn(token) },
                enabled = token.isNotEmpty() && state != AccountViewModel.SignIn.CHECKING,
            ) { Text(stringResource(R.string.sign_in)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Only there while the phone has a memory card, or was told to use one. */
@Composable
internal fun StorageSection(viewModel: AccountViewModel = hiltViewModel()) {
    val places by viewModel.places.collectAsStateWithLifecycle()
    val folder by viewModel.folder.collectAsStateWithLifecycle()
    if (places.size < 2) return
    val context = LocalContext.current
    val current = folder.takeIf { chosen -> places.any { it.path == chosen } }
    SectionTitle(R.string.storage)
    places.forEachIndexed { index, place ->
        SegmentedListItem(
            onClick = { viewModel.setFolder(place.path) },
            shapes = ListItemDefaults.segmentedShapes(index, places.size),
            colors = cardItemColors(),
            modifier = Modifier.semantics { role = Role.RadioButton },
            supportingContent = { Text(stringResource(R.string.free_space, formatBytes(context, place.freeBytes))) },
            trailingContent = { RadioButton(selected = place.path == current, onClick = null) },
        ) { Text(stringResource(if (place.path == null) R.string.place_app else R.string.place_card)) }
    }
}

package com.kernel.ai.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Amber / HuggingFace brand colour — same as in OnboardingScreen. */
private val HfOrange = Color(0xFFFF9D00)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit = {},
    onNavigateToUserProfile: () -> Unit = {},
    onNavigateToMemory: () -> Unit = {},
    onNavigateToVoice: () -> Unit = {},
    onNavigateToModelSettings: () -> Unit = {},
    onNavigateToModelManagement: (preferred: Boolean) -> Unit = {},
    onNavigateToChatPreferences: () -> Unit = {},
    onNavigateToSetupWizard: () -> Unit = {},
    onNavigateToAbout: () -> Unit = {},
    onNavigateToAppPermissions: () -> Unit = {},
    onNavigateToNextcloud: () -> Unit = {},
    onNavigateToClockSettings: () -> Unit = {},
    onNavigateToDateTimeSettings: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
    dateTimeViewModel: DateTimeSettingsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val useSystemColors by viewModel.useSystemColors.collectAsStateWithLifecycle()
    val dateTimeState by dateTimeViewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        viewModel.saveError.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }
    LaunchedEffect(Unit) {
        HomeWidgetPinEvents.confirmed.collect { item ->
            snackbarHostState.showSnackbar(HomeWidgetPinning.addedMessage(item))
        }
    }

    LaunchedEffect(Unit) {
        viewModel.saveSuccess.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState()),
        ) {
            ListItem(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToSetupWizard() },
                headlineContent = { Text("Set up Jandal again") },
                supportingContent = { Text("How Jandal works and download options") },
                leadingContent = { Icon(Icons.Default.Info, contentDescription = null) },
            )
            HorizontalDivider()
            // ── Models ────────────────────────────────────────────────────────
            Text(
                text = "Models",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )

            if (uiState.activeModelLabel.isNotEmpty()) {
                ListItem(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onNavigateToModelManagement(true) },
                    headlineContent = { Text("Preferred model") },
                    supportingContent = {
                        val label = uiState.preferredModel?.displayName ?: "Auto"
                        Text(
                            text = "$label · ${uiState.activeBackend} · ${uiState.activeTier}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    leadingContent = { Icon(Icons.Default.SmartToy, contentDescription = null) },
                    trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = null) },
                )
                HorizontalDivider()
            }

            ListItem(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToModelManagement(false) },
                headlineContent = { Text("Model management") },
                supportingContent = { Text("Downloads, storage and model preferences") },
                leadingContent = { Icon(Icons.Default.Download, contentDescription = null) },
                trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = null) },
            )
            HorizontalDivider()

            ListItem(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToModelSettings() },
                headlineContent = { Text("Model settings") },
                supportingContent = { Text("Inference parameters for Gemma 4 models") },
                leadingContent = { Icon(Icons.Default.Tune, contentDescription = null) },
                trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = null) },
            )
            HorizontalDivider()

            // ── Model availability (tappable) ────────────────────────────────
            ListItem(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToModelManagement(false) },
                headlineContent = { Text("Model availability") },
                supportingContent = {
                    Text(uiState.modelAvailabilitySummary.displaySummary)
                },
                leadingContent = { Icon(Icons.Default.Download, contentDescription = null) },
                trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = null) },
            )
            HorizontalDivider()

            // ── Personal ──────────────────────────────────────────────────────
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Personal",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )

            ListItem(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToUserProfile() },
                headlineContent = { Text("User Profile") },
                supportingContent = { Text("Tell Jandal about yourself") },
                leadingContent = { Icon(Icons.Default.Person, contentDescription = null) },
                trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = null) },
            )
            HorizontalDivider()

            ListItem(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToMemory() },
                headlineContent = { Text("Memory") },
                supportingContent = { Text("Manage stored memories") },
                leadingContent = { Icon(Icons.Default.Bookmarks, contentDescription = null) },
                trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = null) },
            )
            ListItem(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToNextcloud() },
                headlineContent = { Text("Nextcloud Tasks") },
                supportingContent = { Text("Import or publish selected Lists with CalDAV") },
                leadingContent = { Icon(Icons.Default.AccountCircle, contentDescription = null) },
                trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = null) },
            )
            HorizontalDivider()

            ListItem(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToVoice() },
                headlineContent = { Text("Voice & assistant") },
                supportingContent = { Text("Speech, wake word, default assistant and lock-screen actions") },
                leadingContent = { Icon(Icons.Default.Tune, contentDescription = null) },
                trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = null) },
            )
            HorizontalDivider()
            // ── Appearance ────────────────────────────────────────────────────
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Appearance",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            ListItem(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = useSystemColors,
                        role = Role.Switch,
                        onValueChange = { viewModel.setUseSystemColors(it) },
                    ),
                headlineContent = { Text("Use your phone's colours") },
                supportingContent = { Text("Colours from your wallpaper") },
                leadingContent = { Icon(Icons.Default.Palette, contentDescription = null) },
                trailingContent = {
                    Switch(
                        checked = useSystemColors,
                        onCheckedChange = null,
                    )
                },
            )
            HorizontalDivider()


            // ── Home screen ───────────────────────────────────────────────────
            Spacer(modifier = Modifier.height(4.dp))
            HomeScreenSection(
                onRequestPin = { item -> HomeWidgetPinning.request(context, item) },
                onMessage = { message -> scope.launch { snackbarHostState.showSnackbar(message) } },
            )
            // ── App ───────────────────────────────────────────────────────────
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "App",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            ListItem(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToClockSettings() },
                headlineContent = { Text("Clock Preferences") },
                supportingContent = { Text("Timer/alarm duration, snooze behaviour, and sounds") },
                leadingContent = { Icon(Icons.Default.Alarm, contentDescription = null) },
                trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = null) },
            )
            HorizontalDivider()
            ListItem(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToDateTimeSettings() },
                headlineContent = { Text("Date & time") },
                supportingContent = { Text(dateTimeSettingsSummary(dateTimeState)) },
                leadingContent = { Icon(Icons.Default.DateRange, contentDescription = null) },
                trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = null) },
            )
            HorizontalDivider()

            ListItem(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToChatPreferences() },
                headlineContent = { Text("Chat Preferences") },
                supportingContent = { Text("Font size, bubble theme, colours, wallpaper") },
                leadingContent = { Icon(Icons.Default.Forum, contentDescription = null) },
                trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = null) },
            )
            HorizontalDivider()

            ListItem(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToAppPermissions() },
                headlineContent = { Text("App Permissions") },
                supportingContent = { Text("View and grant required permissions") },
                leadingContent = { Icon(Icons.Default.Security, contentDescription = null) },
                trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = null) },
            )
            HorizontalDivider()

            ListItem(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onNavigateToAbout() },
                headlineContent = { Text("About") },
                supportingContent = { Text("Build info and debug tools") },
                leadingContent = { Icon(Icons.Default.Info, contentDescription = null) },
                trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = null) },
            )
            HorizontalDivider()
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun SettingsScreenPreview() {
    MaterialTheme {
        Scaffold(
            topBar = {
                @OptIn(ExperimentalMaterial3Api::class)
                TopAppBar(title = { Text("Settings") })
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                ListItem(
                    headlineContent = { Text("Preferred model") },
                    supportingContent = { Text("Gemma 4 E-4B · GPU · FLAGSHIP") },
                    leadingContent = { Icon(Icons.Default.SmartToy, contentDescription = null) },
                )
                HorizontalDivider()
            }
        }
    }
}

/**
 * Inline row shown in the Settings screen for the HuggingFace account section.
 *
 * - Not signed in: shows an info label + "Sign in" button to launch the OAuth flow.
 * - Signed in: shows username + Sign Out button.
 */
@Composable
private fun HuggingFaceAccountRow(
    isAuthenticated: Boolean,
    username: String?,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onViewLicence: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    if (isAuthenticated) {
        ListItem(
            modifier = modifier.fillMaxWidth(),
            headlineContent = {
                Text(
                    text = if (username != null) "@$username" else "Signed in",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            supportingContent = {
                Column {
                    Text("Gated models unlocked")
                    TextButton(onClick = onViewLicence, contentPadding = PaddingValues(0.dp)) {
                        Text("View licence →", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            leadingContent = {
                Icon(
                    imageVector = Icons.Default.AccountCircle,
                    contentDescription = null,
                    tint = HfOrange,
                )
            },
            trailingContent = {
                TextButton(onClick = onSignOut) {
                    Text("Sign out", color = MaterialTheme.colorScheme.error)
                }
            },
        )
    } else {
        ListItem(
            modifier = modifier.fillMaxWidth(),
            headlineContent = { Text("Not signed in") },
            supportingContent = {
                Column {
                    Text("Required to download gated Hugging Face models. Accept licence before downloading.")
                    TextButton(onClick = onViewLicence, contentPadding = PaddingValues(0.dp)) {
                        Text("View licence →", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            leadingContent = {
                Icon(
                    imageVector = Icons.Default.AccountCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            trailingContent = {
                Button(
                    onClick = onSignIn,
                    colors = ButtonDefaults.buttonColors(containerColor = HfOrange),
                ) {
                    Text("Sign in", color = Color.Black)
                }
            },
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun HuggingFaceAccountRowSignedInPreview() {
    MaterialTheme {
        HuggingFaceAccountRow(
            isAuthenticated = true,
            username = "kerneluser",
            onSignIn = {},
            onSignOut = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun HuggingFaceAccountRowNotSignedInPreview() {
    MaterialTheme {
        HuggingFaceAccountRow(
            isAuthenticated = false,
            username = null,
            onSignIn = {},
            onSignOut = {},
        )
    }
}




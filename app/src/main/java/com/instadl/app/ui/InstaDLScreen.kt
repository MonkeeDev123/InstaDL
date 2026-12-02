package com.instadl.app.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.instadl.app.R
import com.instadl.app.YtDlpInitState
import com.instadl.app.YtDlpUpdateState
import com.instadl.app.data.DownloadEntity
import com.instadl.app.data.DownloadStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import androidx.core.net.toUri

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InstaDLScreen(viewModel: MainViewModel) {
    val downloads by viewModel.downloads.collectAsState()
    val ytDlpInitState by viewModel.ytDlpInitState.collectAsState()
    val ytDlpUpdateState by viewModel.ytDlpUpdateState.collectAsState()
    val ytDlpVersion by viewModel.ytDlpVersion.collectAsState()
    val ytDlpInitErrorDismissed by viewModel.ytDlpInitErrorDismissed.collectAsState()
    val isCheckingPost by viewModel.isCheckingPost.collectAsState()
    val pendingCarouselSelection by viewModel.pendingCarouselSelection.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showAboutDialog by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { message ->
            snackbarHostState.showSnackbar(message.asString(context))
        }
    }

    val initErrorState = ytDlpInitState as? YtDlpInitState.Failed
    if (initErrorState != null && !ytDlpInitErrorDismissed) {
        YtDlpInitErrorDialog(
            errorMessage = initErrorState.errorMessage,
            onRetry = { viewModel.retryYtDlpInit() },
            onDismiss = { viewModel.dismissYtDlpInitError() }
        )
    }

    if (isCheckingPost) {
        CheckingPostDialog(onCancel = { viewModel.cancelPostCheck() })
    }

    pendingCarouselSelection?.let { selection ->
        CarouselDownloadDialog(
            selection = selection,
            onDownloadCurrent = { viewModel.downloadCarouselCurrent() },
            onDownloadAll = { viewModel.downloadCarouselAll() },
            onDismiss = { viewModel.dismissCarouselSelection() },
        )
    }

    if (showAboutDialog) {
        AboutAppDialog(
            ytDlpVersion = ytDlpVersion,
            onDismiss = { showAboutDialog = false },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = when (selectedTab) {
                            0 -> stringResource(R.string.app_name)
                            1 -> stringResource(R.string.title_download_history)
                            else -> stringResource(R.string.title_settings)
                        },
                        fontWeight = FontWeight.SemiBold
                    )
                },
                actions = {
                    if (selectedTab == 0) {
                        IconButton(onClick = { showAboutDialog = true }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
                                contentDescription = stringResource(R.string.cd_about_app)
                            )
                        }
                    } else if (selectedTab == 1 && downloads.any {
                            it.status == DownloadStatus.COMPLETED || it.status == DownloadStatus.FAILED
                        }
                    ) {
                        TextButton(onClick = { viewModel.clearFinished() }) {
                            Text(stringResource(R.string.action_clear))
                        }
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Rounded.Download, contentDescription = null) },
                    label = { Text(stringResource(R.string.tab_download)) }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Rounded.History, contentDescription = null) },
                    label = { Text(stringResource(R.string.tab_history)) }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
                    label = { Text(stringResource(R.string.tab_settings)) }
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (selectedTab) {
                0 -> DownloadTab(
                    activeDownloads = downloads.filter {
                        it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.DOWNLOADING
                    },
                    ytDlpInitState = ytDlpInitState,
                    ytDlpUpdateState = ytDlpUpdateState,
                    onRetryYtDlpInit = { viewModel.retryYtDlpInit() },
                    onUpdateYtDlp = { viewModel.updateYtDlp() },
                    onDownload = { viewModel.startDownload(it) },
                    onCancel = { viewModel.cancelDownload(it) }
                )
                1 -> HistoryTab(
                    downloads = downloads,
                    onRetry = { viewModel.retryDownload(it) },
                    onDelete = { viewModel.deleteItem(it.id) }
                )
                else -> SettingsTab(viewModel = viewModel)
            }
        }
    }
}

@Composable
private fun YtDlpInitErrorDialog(
    errorMessage: String?,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error
            )
        },
        title = {
            Text(
                text = stringResource(R.string.ytdlp_init_error_title),
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.ytdlp_init_error_message),
                    style = MaterialTheme.typography.bodyMedium
                )
                errorMessage?.takeIf { it.isNotBlank() }?.let { details ->
                    SelectionContainer {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = details,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onRetry) {
                Text(stringResource(R.string.action_retry))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        }
    )
}

@Composable
private fun CheckingPostDialog(
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        text = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    strokeWidth = 3.dp
                )
                Text(
                    text = stringResource(R.string.carousel_checking_post),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onCancel) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
private fun CarouselDownloadDialog(
    selection: PendingCarouselSelection,
    onDownloadCurrent: () -> Unit,
    onDownloadAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val postInfo = selection.postInfo
    val items = postInfo.items
    val currentItem = postInfo.currentItem
    val videoCount = items.count { it.isVideo }
    val photoCount = items.size - videoCount
    val previewUrl = currentItem.thumbnailUrl ?: currentItem.mediaUrl.takeIf { !currentItem.isVideo }

    val summaryText = when {
        photoCount > 0 && videoCount > 0 -> stringResource(
            R.string.carousel_summary_mixed,
            items.size,
            photoCount,
            videoCount
        )
        videoCount > 0 -> stringResource(R.string.carousel_summary_videos, items.size)
        else -> stringResource(R.string.carousel_summary_photos, items.size)
    }
    val currentTypeLabel = stringResource(
        if (currentItem.isVideo) R.string.media_type_video else R.string.media_type_photo
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.carousel_dialog_title),
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                        contentAlignment = Alignment.Center
                    ) {
                        if (!previewUrl.isNullOrBlank()) {
                            AsyncImage(
                                model = previewUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                imageVector = if (currentItem.isVideo) Icons.Rounded.Videocam else Icons.Rounded.Image,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (currentItem.isVideo && !previewUrl.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.65f),
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Videocam,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.inverseOnSurface,
                                    modifier = Modifier
                                        .padding(2.dp)
                                        .size(14.dp)
                                )
                            }
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = summaryText,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = stringResource(
                                R.string.carousel_current_item_info,
                                currentItem.index,
                                currentTypeLabel
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onDownloadCurrent,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                R.string.carousel_download_current,
                                currentItem.index
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    FilledTonalButton(
                        onClick = onDownloadAll,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Collections,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                R.string.carousel_download_all,
                                items.size
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
private fun AboutAppDialog(
    ytDlpVersion: String?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val appVersion = remember(context) { getAppVersionName(context) }
    val engineVersionLabel = ytDlpVersion?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.about_ytdlp_bundled)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.about_dialog_title),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = "v$appVersion",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = stringResource(R.string.about_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )

                HorizontalDivider()

                AboutSection(
                    title = stringResource(R.string.about_how_it_works_title),
                    body = stringResource(R.string.about_how_it_works_body),
                )

                AboutSection(
                    title = stringResource(R.string.about_tips_title),
                    body = stringResource(R.string.about_tips_body),
                )

                AboutSection(
                    title = stringResource(R.string.about_privacy_title),
                    body = stringResource(R.string.about_privacy_body),
                )

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AboutInfoRow(
                            label = stringResource(R.string.about_app_version_label),
                            value = appVersion
                        )
                        AboutInfoRow(
                            label = stringResource(R.string.about_ytdlp_version_label),
                            value = engineVersionLabel
                        )
                        AboutInfoRow(
                            label = stringResource(R.string.about_license_label),
                            value = stringResource(R.string.about_license_value)
                        )
                    }
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    val intent = Intent(
                        Intent.ACTION_VIEW,
                        "https://github.com/MonkeeDev123/InstaDL".toUri()
                    )
                    runCatching { context.startActivity(intent) }
                }
            ) {
                Text(stringResource(R.string.about_github_button))
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        }
    )
}

@Composable
private fun AboutSection(
    title: String,
    body: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun AboutInfoRow(
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun getAppVersionName(context: Context): String = runCatching {
    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.PackageInfoFlags.of(0)
        )
    } else {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0)
    }
    info.versionName?.takeIf { it.isNotBlank() } ?: "?"
}.getOrDefault("?")

@Composable
private fun YtDlpInitErrorBanner(
    errorMessage: String?,
    onRetry: () -> Unit,
) {
    ElevatedCard(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer
                )
                Text(
                    text = stringResource(R.string.ytdlp_init_error_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
            Text(
                text = errorMessage?.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.ytdlp_init_error_message),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onRetry) {
                    Text(
                        text = stringResource(R.string.action_retry),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun YtDlpUpdatingBanner() {
    ElevatedCard(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.5.dp,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.ytdlp_updating_banner_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Text(
                    text = stringResource(R.string.ytdlp_updating_banner_message),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
    }
}

@Composable
private fun YtDlpNeedsUpdateBanner(
    errorMessage: String?,
    onUpdate: () -> Unit,
) {
    ElevatedCard(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.SystemUpdate,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer
                )
                Text(
                    text = stringResource(R.string.ytdlp_needs_update_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
            Text(
                text = stringResource(R.string.ytdlp_needs_update_message),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
            errorMessage?.takeIf { it.isNotBlank() }?.let { details ->
                Text(
                    text = details,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.8f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Button(
                    onClick = onUpdate,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.action_download_latest_ytdlp))
                }
            }
        }
    }
}

@Composable
private fun DownloadTab(
    activeDownloads: List<DownloadEntity>,
    ytDlpInitState: YtDlpInitState,
    ytDlpUpdateState: YtDlpUpdateState,
    onRetryYtDlpInit: () -> Unit,
    onUpdateYtDlp: () -> Unit,
    onDownload: (String) -> Unit,
    onCancel: (DownloadEntity) -> Unit
) {
    var linkText by rememberSaveable { mutableStateOf("") }
    val clipboardManager = LocalClipboardManager.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (ytDlpInitState is YtDlpInitState.Failed) {
            item(key = "ytdlp_init_error") {
                YtDlpInitErrorBanner(
                    errorMessage = ytDlpInitState.errorMessage,
                    onRetry = onRetryYtDlpInit
                )
            }
        } else {
            when (ytDlpUpdateState) {
                YtDlpUpdateState.Updating -> {
                    item(key = "ytdlp_updating") {
                        YtDlpUpdatingBanner()
                    }
                }
                is YtDlpUpdateState.NeedsUpdate -> {
                    item(key = "ytdlp_needs_update") {
                        YtDlpNeedsUpdateBanner(
                            errorMessage = ytDlpUpdateState.errorMessage,
                            onUpdate = onUpdateYtDlp
                        )
                    }
                }
                else -> Unit
            }
        }
        item {
            ElevatedCard(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                )
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Text(
                        text = stringResource(R.string.download_card_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.download_card_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        value = linkText,
                        onValueChange = { linkText = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(stringResource(R.string.url_input_placeholder)) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        trailingIcon = {
                            if (linkText.isNotEmpty()) {
                                IconButton(onClick = { linkText = "" }) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.cd_clear_input)
                                    )
                                }
                            }
                        }
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                clipboardManager.getText()?.text?.let { linkText = it }
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(
                                Icons.Rounded.ContentPaste,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.action_paste))
                        }
                        Button(
                            onClick = {
                                if (linkText.isNotBlank()) {
                                    onDownload(linkText)
                                    linkText = ""
                                }
                            },
                            enabled = linkText.isNotBlank(),
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Download,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.action_download))
                        }
                    }
                }
            }
        }

        if (activeDownloads.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.section_active_downloads),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            items(activeDownloads, key = { it.id }) { item ->
                ActiveDownloadCard(item = item, onCancel = { onCancel(item) })
            }
        }
    }
}

@Composable
private fun ActiveDownloadCard(
    item: DownloadEntity,
    onCancel: () -> Unit
) {
    ElevatedCard(shape = RoundedCornerShape(16.dp)) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title.ifBlank { stringResource(R.string.status_preparing) },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = item.url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onCancel) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.action_cancel)
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            if (item.status == DownloadStatus.QUEUED || item.progress == 0) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(
                    progress = { item.progress / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (item.status == DownloadStatus.QUEUED) {
                    stringResource(R.string.status_queued)
                } else {
                    stringResource(R.string.status_progress_percent, item.progress)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun HistoryTab(
    downloads: List<DownloadEntity>,
    onRetry: (DownloadEntity) -> Unit,
    onDelete: (DownloadEntity) -> Unit
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val dateFormat = remember(configuration) {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.getDefault())
    }
    var selectedItemId by rememberSaveable { mutableStateOf<Long?>(null) }
    val selectedItem = remember(downloads, selectedItemId) {
        selectedItemId?.let { id -> downloads.firstOrNull { it.id == id } }
    }

    if (selectedItem != null) {
        DownloadDetailsDialog(
            item = selectedItem,
            onDismiss = { selectedItemId = null },
            onOpen = { item ->
                val uri = item.mediaUri?.let(Uri::parse) ?: return@DownloadDetailsDialog
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, if (item.isVideo) "video/*" else "image/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching { context.startActivity(intent) }.onFailure {
                    Toast.makeText(
                        context,
                        context.getString(R.string.error_open_file),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
            onRetry = { item ->
                onRetry(item)
                selectedItemId = null
            }
        )
    }

    if (downloads.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = stringResource(R.string.history_empty),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(downloads, key = { it.id }) { item ->
            ElevatedCard(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { selectedItemId = item.id }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                        contentAlignment = Alignment.Center
                    ) {
                        if (!item.mediaUri.isNullOrBlank() && !item.isVideo) {
                            AsyncImage(
                                model = item.mediaUri.toUri(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                imageVector = if (item.isVideo) Icons.Rounded.Videocam else Icons.Rounded.Image,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    Spacer(Modifier.width(12.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.title.ifBlank { stringResource(R.string.status_preparing) },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val statusText = when (item.status) {
                            DownloadStatus.QUEUED -> stringResource(R.string.status_queued)
                            DownloadStatus.DOWNLOADING -> stringResource(
                                R.string.status_downloading_percent,
                                item.progress
                            )
                            DownloadStatus.COMPLETED -> stringResource(
                                R.string.status_saved_at,
                                dateFormat.format(Date(item.timestamp))
                            )
                            DownloadStatus.FAILED -> item.errorMessage
                                ?: stringResource(R.string.error_download_generic)
                        }
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (item.status == DownloadStatus.FAILED) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (item.status == DownloadStatus.FAILED) {
                        IconButton(onClick = { onRetry(item) }) {
                            Icon(
                                Icons.Rounded.Refresh,
                                contentDescription = stringResource(R.string.action_retry)
                            )
                        }
                    }
                    IconButton(onClick = { onDelete(item) }) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = stringResource(R.string.action_delete)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadDetailsDialog(
    item: DownloadEntity,
    onDismiss: () -> Unit,
    onOpen: (DownloadEntity) -> Unit,
    onRetry: (DownloadEntity) -> Unit,
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    var resolvedItem by remember(item) { mutableStateOf(item) }

    LaunchedEffect(item) {
        val needsResolve = item.status == DownloadStatus.COMPLETED &&
            !item.mediaUri.isNullOrBlank() &&
            (
                item.fileSizeBytes == null ||
                    item.width == null ||
                    item.height == null ||
                    item.savedPath == null ||
                    (item.isVideo && item.durationMs == null)
                )
        if (needsResolve) {
            resolvedItem = withContext(Dispatchers.IO) {
                resolveMissingMetadataFromUri(context, item)
            }
        }
    }

    val canOpen = resolvedItem.status == DownloadStatus.COMPLETED && !resolvedItem.mediaUri.isNullOrBlank()
    val canRetry = resolvedItem.status == DownloadStatus.FAILED

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.details_dialog_title),
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            SelectionContainer {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    DetailRow(
                        label = stringResource(R.string.details_title),
                        value = resolvedItem.title.ifBlank { stringResource(R.string.status_preparing) }
                    )

                    resolvedItem.url.takeIf { it.isNotBlank() }?.let { sourceUrl ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.details_url),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = sourceUrl,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            IconButton(
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(sourceUrl))
                                    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.msg_link_copied),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentCopy,
                                    contentDescription = stringResource(R.string.cd_copy_link),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    resolvedItem.description?.takeIf { it.isNotBlank() }?.let { description ->
                        DetailRow(
                            label = stringResource(R.string.details_description),
                            value = description
                        )
                    }

                    resolvedItem.fileSizeBytes?.takeIf { it > 0L }?.let { sizeBytes ->
                        DetailRow(
                            label = stringResource(R.string.details_file_size),
                            value = Formatter.formatFileSize(context, sizeBytes)
                        )
                    }

                    val width = resolvedItem.width
                    val height = resolvedItem.height
                    if (width != null && height != null && width > 0 && height > 0) {
                        DetailRow(
                            label = stringResource(R.string.details_dimensions),
                            value = stringResource(R.string.details_dimensions_value, width, height)
                        )
                    }

                    if (resolvedItem.isVideo) {
                        resolvedItem.durationMs?.takeIf { it > 0L }?.let { durationMs ->
                            DetailRow(
                                label = stringResource(R.string.details_duration),
                                value = formatDuration(durationMs)
                            )
                        }
                    }

                    resolvedItem.savedPath?.takeIf { it.isNotBlank() }?.let { path ->
                        DetailRow(
                            label = stringResource(R.string.details_saved_path),
                            value = path
                        )
                    }

                    resolvedItem.errorMessage?.takeIf { it.isNotBlank() }?.let { error ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = stringResource(R.string.details_error),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error
                            )
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = error,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                canOpen -> TextButton(onClick = { onOpen(resolvedItem) }) {
                    Text(stringResource(R.string.action_open))
                }
                canRetry -> TextButton(onClick = { onRetry(resolvedItem) }) {
                    Text(stringResource(R.string.action_retry))
                }
                else -> TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.action_close))
                }
            }
        },
        dismissButton = if (canOpen || canRetry) {
            {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.action_close))
                }
            }
        } else {
            null
        }
    )
}

@Composable
private fun DetailRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

private fun formatDuration(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.getDefault(), "%d:%02d", minutes, seconds)
    }
}

private fun resolveMissingMetadataFromUri(context: Context, item: DownloadEntity): DownloadEntity {
    val uriString = item.mediaUri ?: return item
    val uri = uriString.toUri()
    var fileSize = item.fileSizeBytes
    var width = item.width
    var height = item.height
    var durationMs = item.durationMs
    var savedPath = item.savedPath

    if (uri.scheme == "file") {
        val file = uri.path?.let(::File)
        if (file != null && file.exists()) {
            if (fileSize == null) fileSize = file.length().takeIf { it > 0L }
            if (savedPath == null) savedPath = file.absolutePath
        }
    } else {
        val projection = buildList {
            add(MediaStore.MediaColumns.SIZE)
            add(MediaStore.MediaColumns.WIDTH)
            add(MediaStore.MediaColumns.HEIGHT)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.MediaColumns.RELATIVE_PATH)
            } else {
                @Suppress("DEPRECATION")
                add(MediaStore.MediaColumns.DATA)
            }
            if (item.isVideo) {
                add(MediaStore.Video.VideoColumns.DURATION)
            }
        }.toTypedArray()

        runCatching {
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    if (fileSize == null) {
                        val idx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                        if (idx >= 0) fileSize = cursor.getLong(idx).takeIf { it > 0L }
                    }
                    if (width == null) {
                        val idx = cursor.getColumnIndex(MediaStore.MediaColumns.WIDTH)
                        if (idx >= 0) width = cursor.getInt(idx).takeIf { it > 0 }
                    }
                    if (height == null) {
                        val idx = cursor.getColumnIndex(MediaStore.MediaColumns.HEIGHT)
                        if (idx >= 0) height = cursor.getInt(idx).takeIf { it > 0 }
                    }
                    if (item.isVideo && durationMs == null) {
                        val idx = cursor.getColumnIndex(MediaStore.Video.VideoColumns.DURATION)
                        if (idx >= 0) durationMs = cursor.getLong(idx).takeIf { it > 0L }
                    }
                    if (savedPath == null) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            val relIdx = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                            val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                            val rel = if (relIdx >= 0) cursor.getString(relIdx)?.trimEnd('/') else null
                            val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                            savedPath = listOfNotNull(rel, name).joinToString("/").ifBlank { null }
                        } else {
                            @Suppress("DEPRECATION")
                            val dataIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                            if (dataIdx >= 0) savedPath = cursor.getString(dataIdx)?.ifBlank { null }
                        }
                    }
                }
            }
        }
    }

    if (item.isVideo && (width == null || height == null || durationMs == null)) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            if (width == null || height == null) {
                val rawW = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull()
                    ?.takeIf { it > 0 }
                val rawH = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull()
                    ?.takeIf { it > 0 }
                val rotation = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                    ?.toIntOrNull() ?: 0
                if (rotation == 90 || rotation == 270) {
                    width = width ?: rawH
                    height = height ?: rawW
                } else {
                    width = width ?: rawW
                    height = height ?: rawH
                }
            }
            if (durationMs == null) {
                durationMs = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
            }
        } catch (_: Exception) {
            // Ignore unreadable media
        } finally {
            runCatching { retriever.release() }
        }
    } else if (!item.isVideo && (width == null || height == null)) {
        runCatching {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, options)
            }
            width = width ?: options.outWidth.takeIf { it > 0 }
            height = height ?: options.outHeight.takeIf { it > 0 }
        }
    }

    return item.copy(
        fileSizeBytes = fileSize,
        width = width,
        height = height,
        durationMs = durationMs,
        savedPath = savedPath
    )
}

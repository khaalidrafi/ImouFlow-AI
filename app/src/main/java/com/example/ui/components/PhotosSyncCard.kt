package com.example.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.model.PhotosSyncConfig
import com.example.ui.ActionFeedbackState

@Composable
fun PhotosSyncSettingsCard(
    photosSyncConfig: PhotosSyncConfig,
    photosAuthorized: Boolean,
    photosFeedback: ActionFeedbackState,
    onAuthorizePhotos: () -> Unit,
    onUpdatePhotosConfig: ((PhotosSyncConfig) -> PhotosSyncConfig) -> Unit,
    modifier: Modifier = Modifier
) {
    var albumDraft by remember { mutableStateOf(photosSyncConfig.albumTitle) }
    LaunchedEffect(photosSyncConfig.albumTitle) {
        albumDraft = photosSyncConfig.albumTitle
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.medium,
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), MaterialTheme.shapes.medium)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.CloudUpload, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Google Photos API & Cleanup", style = MaterialTheme.typography.titleMedium)
                }
                StatusPillBadge(
                    text = if (photosAuthorized) "Authorized" else "Not Linked",
                    containerColor = if (photosAuthorized) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    contentColor = if (photosAuthorized) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    dotColor = if (photosAuthorized) MaterialTheme.colorScheme.secondary else null
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            FeedbackBanner(state = photosFeedback)
            if (photosFeedback !is ActionFeedbackState.Idle) {
                Spacer(modifier = Modifier.height(8.dp))
            }

            OutlinedButton(
                onClick = onAuthorizePhotos,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("authorize_photos_button")
            ) {
                Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    if (photosAuthorized) {
                        "Re-Verify Google Photos OAuth"
                    } else {
                        "Authorize Google Photos Upload API"
                    }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            PhotosToggleRow(
                title = "Auto-Upload Every Captured Clip",
                subtitle = "Uploads new MP4s immediately via Google Photos Library API.",
                checked = photosSyncConfig.autoUploadEnabled,
                onCheckedChange = { checked ->
                    onUpdatePhotosConfig { it.copy(autoUploadEnabled = checked) }
                },
                testTag = "photos_auto_upload_switch"
            )

            PhotosToggleRow(
                title = "Delete Local Media After Upload",
                subtitle = "Removes the MediaStore MP4 from phone storage once Photos confirms upload.",
                checked = photosSyncConfig.deleteLocalAfterUpload,
                onCheckedChange = { checked ->
                    onUpdatePhotosConfig { it.copy(deleteLocalAfterUpload = checked) }
                },
                testTag = "photos_delete_local_switch"
            )

            PhotosToggleRow(
                title = "Upload on Unmetered Wi-Fi Only",
                subtitle = "Skips Photos API upload when on metered cellular data.",
                checked = photosSyncConfig.uploadWifiOnly,
                onCheckedChange = { checked ->
                    onUpdatePhotosConfig { it.copy(uploadWifiOnly = checked) }
                },
                testTag = "photos_wifi_only_switch"
            )

            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = albumDraft,
                onValueChange = {
                    albumDraft = it
                    onUpdatePhotosConfig { cfg -> cfg.copy(albumTitle = it) }
                },
                label = { Text("Destination Google Photos Album") },
                placeholder = { Text("Imou AI Police Clips (blank = library root)") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("photos_album_title_input")
            )
        }
    }
}

@Composable
private fun PhotosToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

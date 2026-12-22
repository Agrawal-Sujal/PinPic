package com.sunflower.pinpic.presentation.common

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.sunflower.pinpic.domain.model.Photo
import com.sunflower.pinpic.presentation.gallery.components.EditedBadge
import java.io.File

@Composable
fun PhotoInfoDialog(
    photo: Photo,
    onDismissRequest: () -> Unit,
    onEditClick: (() -> Unit)? = null
) {
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text("Photo Info") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val sizeString = photo.photoUrl.let { uri ->
                    val file = File(uri)
                    if (file.exists()) Formatter.formatShortFileSize(context, file.length()) else "N/A"
                }

                Text("Name: ${photo.photoName}")
                Text("Size: $sizeString")
                Text("Visibility: ${photo.visibility.name}")

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Date: ${photo.takenAt}")
                    if (photo.isDateEdited) {
                        Spacer(modifier = Modifier.width(8.dp))
                        EditedBadge()
                    }
                }
                if (photo.isDateEdited && !photo.originalTakenAt.isNullOrBlank()) {
                    Text(
                        text = "Original date: ${photo.originalTakenAt}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                val loc = photo.location
                if (loc != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Location: ${loc.locationName}")
                        if (photo.isLocationEdited) {
                            Spacer(modifier = Modifier.width(8.dp))
                            EditedBadge()
                        }
                    }
                    Text(
                        text = "Coordinates: ${"%.6f".format(loc.latitude)}, ${"%.6f".format(loc.longitude)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text("Location: Not set")
                }
                if (photo.isLocationEdited && !photo.originalLocationName.isNullOrBlank()) {
                    Text(
                        text = "Original location: ${photo.originalLocationName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        dismissButton = if (onEditClick != null) {
            {
                TextButton(onClick = {
                    onDismissRequest()
                    onEditClick()
                }) {
                    Text("Edit")
                }
            }
        } else null,
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text("Close")
            }
        }
    )
}

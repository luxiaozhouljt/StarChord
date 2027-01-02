package com.starchord.app.ui.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.starchord.app.core.model.Track
import com.starchord.app.core.model.UserPlaylist
import com.starchord.app.data.artworkModelUri
import com.starchord.app.ui.components.SecondaryText
import com.starchord.app.ui.components.CoverArtwork
import com.starchord.app.ui.components.HeadphoneStar
import com.starchord.app.ui.components.VinylSheet
import com.starchord.app.ui.theme.VinylColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistSheet(
    track: Track,
    playlists: List<UserPlaylist>,
    resolvePlaylistArtwork: (UserPlaylist) -> String?,
    onDismiss: () -> Unit,
    onSelectPlaylist: (String) -> Unit,
    onCreateAndAdd: (String) -> Unit
) {
    val key = remember(track) { track.stableKey }
    var creating by rememberSaveable(key) { mutableStateOf(playlists.isEmpty()) }
    VinylSheet(onDismiss, VinylColors.Ink) {
        if (creating) {
            NewPlaylistForm(
                track = track,
                onCancel = { if (playlists.isEmpty()) onDismiss() else creating = false },
                onCreate = { name ->
                    onCreateAndAdd(name)
                    onDismiss()
                }
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp)
            ) {
                item {
                    SheetSongHeader("加入歌单", track, onDismiss)
                    Row(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "我的歌单 · ${playlists.size}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { creating = true }) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(19.dp))
                            Text("新建歌单", modifier = Modifier.padding(start = 4.dp))
                        }
                    }
                }
                items(playlists, key = { it.id }) { playlist ->
                    val artwork = resolvePlaylistArtwork(playlist)
                    PlaylistChoice(playlist, key, artwork) {
                        onSelectPlaylist(playlist.id)
                        onDismiss()
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetSongHeader(title: String, track: Track, onDismiss: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        IconButton(onClick = onDismiss) {
            Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = VinylColors.SecondaryInk)
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(VinylColors.ElevatedCard)
            .border(0.7.dp, VinylColors.HairlineBorder, RoundedCornerShape(18.dp))
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CoverArtwork(track.artworkModelUri(), contentDescription = null, size = 52.dp, cornerRadius = 12.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(track.title, color = VinylColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, color = VinylColors.SecondaryInk)
        }
        HeadphoneStar(Modifier.size(54.dp))
    }
}

@Composable
private fun PlaylistChoice(
    playlist: UserPlaylist,
    trackKey: String,
    artwork: String?,
    onAdd: () -> Unit
) {
    val added = remember(playlist, trackKey) {
        if (playlist.trackKeys.isNotEmpty()) trackKey in playlist.trackKeys
        else playlist.importedTracks.any { it.stableKey == trackKey }
    }
    val count = playlist.trackKeys.size.takeIf { it > 0 } ?: playlist.importedTracks.size
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(VinylColors.ElevatedCard)
            .border(0.6.dp, VinylColors.HairlineBorder, RoundedCornerShape(16.dp))
            .clickable(enabled = !added, role = Role.Button, onClickLabel = "加入此歌单", onClick = onAdd)
            .heightIn(min = 62.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        CoverArtwork(artwork, contentDescription = null, size = 44.dp, cornerRadius = 11.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(playlist.name, color = VinylColors.Ink, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            SecondaryText("$count 首")
        }
        if (added) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Rounded.Check, contentDescription = null, tint = VinylColors.Accent, modifier = Modifier.size(17.dp))
                Text("已加入", color = VinylColors.Accent, style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            Icon(Icons.Rounded.Add, contentDescription = null, tint = VinylColors.SecondaryInk)
        }
    }
}

@Composable
private fun NewPlaylistForm(track: Track, onCancel: () -> Unit, onCreate: (String) -> Unit) {
    var name by rememberSaveable(track.stableKey) { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val submit = { if (name.isNotBlank()) onCreate(name.trim()) }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(bottom = 24.dp)
    ) {
        SheetSongHeader("新建歌单", track, onCancel)
        TextField(
            value = name,
            onValueChange = { name = it },
            modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp).focusRequester(focus),
            placeholder = { Text("输入歌单名称") },
            singleLine = true,
            shape = RoundedCornerShape(18.dp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = VinylColors.Panel,
                unfocusedContainerColor = VinylColors.Panel,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() })
        )
        Button(onClick = submit, enabled = name.isNotBlank(), modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
            Text("创建并加入")
        }
    }
    LaunchedEffect(focus) { focus.requestFocus() }
}

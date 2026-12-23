package com.nunatv.app.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "local_playlists")
data class LocalPlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "local_playlist_items",
    primaryKeys = ["playlistId", "videoId"]
)
data class LocalPlaylistItemEntity(
    val playlistId: Long,
    val videoId: Long,
    val position: Int,
    val addedAt: Long = System.currentTimeMillis()
)

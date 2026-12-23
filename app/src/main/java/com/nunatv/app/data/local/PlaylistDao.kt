package com.nunatv.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM local_playlists ORDER BY createdAt DESC")
    fun getAll(): Flow<List<LocalPlaylistEntity>>

    @Query("SELECT * FROM local_playlist_items WHERE playlistId = :playlistId ORDER BY position")
    fun getItems(playlistId: Long): Flow<List<LocalPlaylistItemEntity>>

    @Insert
    suspend fun insert(playlist: LocalPlaylistEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addItem(item: LocalPlaylistItemEntity)

    @Query("DELETE FROM local_playlist_items WHERE playlistId = :playlistId AND videoId = :videoId")
    suspend fun removeItem(playlistId: Long, videoId: Long)

    @Query("DELETE FROM local_playlists WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM local_playlist_items WHERE playlistId = :id")
    suspend fun deleteItems(id: Long)

    @Query("SELECT * FROM local_playlists")
    suspend fun list(): List<LocalPlaylistEntity>

    @Query("SELECT * FROM local_playlist_items")
    suspend fun listItems(): List<LocalPlaylistItemEntity>

    @Query("SELECT * FROM local_playlist_items WHERE playlistId = :playlistId ORDER BY position")
    suspend fun listItems(playlistId: Long): List<LocalPlaylistItemEntity>
}

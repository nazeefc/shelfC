package com.example.shelfcomp.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DisplayDao {
    @Query("SELECT * FROM displays ORDER BY display_order ASC")
    fun observeAll(): Flow<List<DisplayEntity>>

    @Query("SELECT * FROM displays WHERE display_id = :displayId LIMIT 1")
    fun observeById(displayId: String): Flow<DisplayEntity?>

    @Query("SELECT COUNT(*) FROM displays")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(displays: List<DisplayEntity>)

    @Query(
        "UPDATE displays SET after_image_path = :afterImagePath, " +
            "after_image_time = :afterImageTime WHERE display_id = :displayId"
    )
    suspend fun updateAfterImagePath(
        displayId: String,
        afterImagePath: String,
        afterImageTime: String
    )

    @Query("DELETE FROM displays")
    suspend fun deleteAll()
}

@Dao
interface SkuDao {
    @Query("SELECT * FROM skus WHERE display_id = :displayId ORDER BY id ASC")
    fun observeForDisplay(displayId: String): Flow<List<SkuEntity>>

    @Query("SELECT COUNT(*) FROM skus")
    suspend fun count(): Int

    @Insert
    suspend fun insertAll(skus: List<SkuEntity>)

    @Query("DELETE FROM skus")
    suspend fun deleteAll()
}

package com.example.shelfcomp.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [DisplayEntity::class, SkuEntity::class],
    version = 1,
    exportSchema = false
)
abstract class ShelfDatabase : RoomDatabase() {
    abstract fun displayDao(): DisplayDao
    abstract fun skuDao(): SkuDao

    companion object {
        @Volatile
        private var instance: ShelfDatabase? = null

        fun getInstance(context: Context): ShelfDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    ShelfDatabase::class.java,
                    "shelf_comp.db"
                ).build().also { instance = it }
            }
    }
}

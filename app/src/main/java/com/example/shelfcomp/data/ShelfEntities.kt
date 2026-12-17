package com.example.shelfcomp.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "displays")
data class DisplayEntity(
    @PrimaryKey
    @ColumnInfo(name = "display_id")
    val displayId: String,
    @ColumnInfo(name = "display_order")
    val displayOrder: Int,
    val store: String,
    @ColumnInfo(name = "column_1")
    val column1: Int,
    val team: Int,
    val merchandiser: String,
    val completion: Int,
    @ColumnInfo(name = "planogram_url")
    val planogramUrl: String?,
    @ColumnInfo(name = "after_image_path")
    val afterImagePath: String?,
    @ColumnInfo(name = "after_image_time")
    val afterImageTime: String?,
    @ColumnInfo(name = "sku_count")
    val skuCount: Int
)

@Entity(
    tableName = "skus",
    indices = [Index(value = ["display_id"])]
)
data class SkuEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val store: String,
    @ColumnInfo(name = "merchandiser")
    val merchandiser: String,
    @ColumnInfo(name = "display_id")
    val displayId: String,
    val completion: Int,
    @ColumnInfo(name = "category_3")
    val category3: String,
    @ColumnInfo(name = "article_no")
    val articleNo: Int?,
    @ColumnInfo(name = "sku_name")
    val skuName: String,
    @ColumnInfo(name = "sku_image")
    val skuImage: String
)

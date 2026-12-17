package com.example.shelfcomp.data

import android.content.Context
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

object JsonDataSeeder {
    private const val ASSET_NAME = "S507_Team3_Displays_SKUs.json"

    suspend fun seedIfNeeded(context: Context, database: ShelfDatabase) = withContext(Dispatchers.IO) {
        val root = context.assets.open(ASSET_NAME).bufferedReader().use { reader ->
            JSONObject(reader.readText())
        }
        val displayArray = root.optJSONArray("Displays") ?: JSONArray()
        val expectedDisplayCount = root.optInt("DisplayCount", displayArray.length())
        val expectedSkuCount = root.optInt(
            "SKUCount",
            (0 until displayArray.length()).sumOf { index ->
                displayArray.optJSONObject(index)?.optJSONArray("SKUs")?.length() ?: 0
            }
        )

        if (
            database.displayDao().count() == expectedDisplayCount &&
            database.skuDao().count() == expectedSkuCount
        ) {
            return@withContext
        }

        val displays = ArrayList<DisplayEntity>(displayArray.length())
        val skus = ArrayList<SkuEntity>(expectedSkuCount)

        for (displayIndex in 0 until displayArray.length()) {
            val display = displayArray.getJSONObject(displayIndex)
            val displayId = display.optString("DisplayID")
            displays += DisplayEntity(
                displayId = displayId,
                displayOrder = displayIndex,
                store = display.optString("Store"),
                column1 = display.optInt("Column1"),
                team = display.optInt("Team"),
                merchandiser = display.optString("Merchandiser"),
                completion = display.optInt("Completion"),
                planogramUrl = display.nullableString("Planogram"),
                afterImagePath = display.nullableString("AfterImagePath"),
                afterImageTime = display.nullableString("AfterImageTime"),
                skuCount = display.optInt("SKUCount")
            )

            val skuArray = display.optJSONArray("SKUs") ?: JSONArray()
            for (skuIndex in 0 until skuArray.length()) {
                val sku = skuArray.getJSONObject(skuIndex)
                skus += SkuEntity(
                    store = sku.optString("Store"),
                    merchandiser = sku.optString("Merchandiser"),
                    displayId = sku.optString("DisplayID", displayId),
                    completion = sku.optInt("Completion"),
                    category3 = sku.optString("Category3"),
                    articleNo = sku.nullableInt("ArticleNo"),
                    skuName = sku.optString("SKU"),
                    skuImage = sku.optString("SKUImage")
                )
            }
        }

        database.withTransaction {
            database.skuDao().deleteAll()
            database.displayDao().deleteAll()
            database.displayDao().insertAll(displays)
            database.skuDao().insertAll(skus)
        }
    }

    private fun JSONObject.nullableString(key: String): String? =
        if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotBlank() } else null

    private fun JSONObject.nullableInt(key: String): Int? =
        if (has(key) && !isNull(key)) optInt(key) else null
}

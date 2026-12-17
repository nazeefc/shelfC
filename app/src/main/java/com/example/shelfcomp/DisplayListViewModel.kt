package com.example.shelfcomp

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.shelfcomp.data.DisplayEntity
import com.example.shelfcomp.data.JsonDataSeeder
import com.example.shelfcomp.data.ShelfDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

class DisplayListViewModel(application: Application) : AndroidViewModel(application) {
    private val database = ShelfDatabase.getInstance(application)

    val displays: Flow<List<DisplayEntity>> = database.displayDao().observeAll()

    init {
        viewModelScope.launch {
            JsonDataSeeder.seedIfNeeded(application, database)
        }
    }
}

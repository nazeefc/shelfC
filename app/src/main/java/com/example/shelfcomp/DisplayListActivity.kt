package com.example.shelfcomp

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class DisplayListActivity : AppCompatActivity() {
    private lateinit var viewModel: DisplayListViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        viewModel = ViewModelProvider(this)[DisplayListViewModel::class.java]
        title = "Displays"

        val adapter = DisplayAdapter()
        val recyclerView = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@DisplayListActivity)
            this.adapter = adapter
            setHasFixedSize(true)
        }
        setContentView(recyclerView)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.displays.collectLatest(adapter::submitList)
            }
        }
    }
}

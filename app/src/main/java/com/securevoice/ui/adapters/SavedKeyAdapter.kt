package com.securevoice.ui.adapters

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.securevoice.R

class SavedKeyAdapter(
    val items: MutableList<Pair<String, String>>  // (alias, fingerprint)
) : RecyclerView.Adapter<SavedKeyAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val aliasText: TextView = view.findViewById(R.id.text_key_alias)
        val fingerprintText: TextView = view.findViewById(R.id.text_key_fingerprint)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_saved_key, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val (alias, fingerprint) = items[position]
        holder.aliasText.text = alias
        holder.fingerprintText.text = fingerprint
    }

    override fun getItemCount() = items.size
}

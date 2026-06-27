package com.securevoice.ui.fragments

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.securevoice.R
import com.securevoice.crypto.KeyManager
import com.securevoice.ui.adapters.SavedKeyAdapter

class KeysFragment : Fragment() {

    private lateinit var inputAlias: TextInputEditText
    private lateinit var inputPassphrase: TextInputEditText
    private lateinit var recyclerView: RecyclerView
    private lateinit var adapter: SavedKeyAdapter

    private val PREFS_NAME = "saved_key_aliases"
    private val KEY_ALIASES = "aliases"

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        return inflater.inflate(R.layout.fragment_keys, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        inputAlias = view.findViewById(R.id.input_key_alias)
        inputPassphrase = view.findViewById(R.id.input_key_passphrase)
        recyclerView = view.findViewById(R.id.recycler_keys)

        // Setup RecyclerView
        adapter = SavedKeyAdapter(mutableListOf())
        recyclerView.layoutManager = LinearLayoutManager(context)
        recyclerView.adapter = adapter

        // Swipe to delete
        val swipeHandler = object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) = false
            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val pos = viewHolder.adapterPosition
                val alias = adapter.items[pos].first
                removeAlias(alias)
                adapter.items.removeAt(pos)
                adapter.notifyItemRemoved(pos)
                Toast.makeText(context, getString(R.string.key_deleted, alias), Toast.LENGTH_SHORT).show()
            }
        }
        ItemTouchHelper(swipeHandler).attachToRecyclerView(recyclerView)

        // Save key button
        view.findViewById<MaterialButton>(R.id.btn_save_key).setOnClickListener {
            val alias = inputAlias.text.toString().trim()
            val passphrase = inputPassphrase.text.toString().trim()

            if (alias.isEmpty()) { inputAlias.error = "Enter a name"; return@setOnClickListener }
            if (passphrase.isEmpty()) { inputPassphrase.error = "Enter passphrase"; return@setOnClickListener }

            val salt = KeyManager.generateSalt()
            val key = KeyManager.deriveKey(passphrase, salt)
            KeyManager.saveKey(alias, key)
            addAlias(alias)

            inputAlias.text?.clear()
            inputPassphrase.text?.clear()

            loadKeys()
            Toast.makeText(context, getString(R.string.key_saved, alias), Toast.LENGTH_SHORT).show()
        }

        // Panic wipe
        view.findViewById<MaterialButton>(R.id.btn_panic_wipe).setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.panic_dialog_title))
                .setMessage(getString(R.string.panic_dialog_message))
                .setPositiveButton(getString(R.string.panic_confirm)) { _, _ ->
                    KeyManager.deleteAllKeys()
                    clearAllAliases()
                    loadKeys()
                    Toast.makeText(context, getString(R.string.keys_wiped), Toast.LENGTH_LONG).show()
                }
                .setNegativeButton(getString(R.string.panic_cancel), null)
                .show()
        }

        loadKeys()
    }

    private fun loadKeys() {
        val prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val aliases = prefs.getStringSet(KEY_ALIASES, emptySet())?.toList()?.sorted() ?: emptyList()

        val items = aliases.mapNotNull { alias ->
            val key = KeyManager.loadKey(alias)
            if (key != null) {
                val fp = KeyManager.keyFingerprint(key)
                Pair(alias, "🔑 $fp")
            } else {
                Pair(alias, "⚠️ unavailable")
            }
        }

        adapter.items.clear()
        adapter.items.addAll(items.toMutableList())
        adapter.notifyDataSetChanged()
    }

    private fun addAlias(alias: String) {
        val prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val aliases = prefs.getStringSet(KEY_ALIASES, mutableSetOf())?.toMutableSet() ?: mutableSetOf()
        aliases.add(alias)
        prefs.edit().putStringSet(KEY_ALIASES, aliases).apply()
    }

    private fun removeAlias(alias: String) {
        val prefs = requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val aliases = prefs.getStringSet(KEY_ALIASES, mutableSetOf())?.toMutableSet() ?: mutableSetOf()
        aliases.remove(alias)
        prefs.edit().putStringSet(KEY_ALIASES, aliases).apply()
    }

    private fun clearAllAliases() {
        requireContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_ALIASES).apply()
    }
}

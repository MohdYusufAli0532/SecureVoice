package com.securevoice.ui.fragments

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.securevoice.R
import com.securevoice.ui.MainActivity

class SettingsFragment : Fragment() {

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        return inflater.inflate(R.layout.fragment_settings, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val deviceId = (activity as MainActivity).callManager.deviceId

        // Device ID
        val deviceIdText = view.findViewById<TextView>(R.id.settings_device_id)
        deviceIdText.text = deviceId

        // Copy button
        view.findViewById<MaterialButton>(R.id.btn_copy_device_id).setOnClickListener {
            val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Device ID", deviceId))
            Toast.makeText(context, getString(R.string.copied_to_clipboard), Toast.LENGTH_SHORT).show()
        }

        // UDP port — load from prefs
        val prefs = requireContext().getSharedPreferences("securevoice_settings", Context.MODE_PRIVATE)
        val portInput = view.findViewById<TextInputEditText>(R.id.input_udp_port)
        portInput.setText(prefs.getInt("udp_port", 5004).toString())

        // Save port on focus loss
        portInput.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                val port = portInput.text.toString().toIntOrNull() ?: 5004
                prefs.edit().putInt("udp_port", port).apply()
            }
        }

        // Alien mode style
        val radioGroup = view.findViewById<RadioGroup>(R.id.radio_alien_style)
        val savedStyle = prefs.getString("alien_style", "both")
        when (savedStyle) {
            "static" -> radioGroup.check(R.id.radio_static)
            "inversion" -> radioGroup.check(R.id.radio_inversion)
            else -> radioGroup.check(R.id.radio_both)
        }

        radioGroup.setOnCheckedChangeListener { _, checkedId ->
            val style = when (checkedId) {
                R.id.radio_static -> "static"
                R.id.radio_inversion -> "inversion"
                else -> "both"
            }
            prefs.edit().putString("alien_style", style).apply()
        }
    }
}

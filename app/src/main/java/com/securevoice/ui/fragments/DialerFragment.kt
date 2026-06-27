package com.securevoice.ui.fragments

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.securevoice.R
import com.securevoice.crypto.KeyManager
import com.securevoice.ui.MainActivity

class DialerFragment : Fragment() {

    private lateinit var deviceIdText: TextView
    private lateinit var inputDeviceId: TextInputEditText
    private lateinit var inputPassphrase: TextInputEditText
    private lateinit var strengthBar: View
    private lateinit var strengthLabel: TextView
    private lateinit var spinner: Spinner
    private lateinit var btnCall: MaterialButton
    private lateinit var statusText: TextView

    private var pendingAction: (() -> Unit)? = null
    private val micPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) pendingAction?.invoke()
        else Toast.makeText(context, "Mic permission required", Toast.LENGTH_SHORT).show()
        pendingAction = null
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        return inflater.inflate(R.layout.fragment_dialer, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        deviceIdText = view.findViewById(R.id.text_my_device_id)
        inputDeviceId = view.findViewById(R.id.input_device_id)
        inputPassphrase = view.findViewById(R.id.input_passphrase)
        strengthBar = view.findViewById(R.id.strength_bar)
        strengthLabel = view.findViewById(R.id.strength_label)
        spinner = view.findViewById(R.id.spinner_saved_keys)
        btnCall = view.findViewById(R.id.btn_secure_call)
        statusText = view.findViewById(R.id.dialer_status)

        val callManager = (activity as MainActivity).callManager
        deviceIdText.text = callManager.deviceId

        // Copy button
        view.findViewById<MaterialButton>(R.id.btn_copy_id).setOnClickListener {
            val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Device ID", callManager.deviceId))
            Toast.makeText(context, getString(R.string.copied_to_clipboard), Toast.LENGTH_SHORT).show()
        }

        // Passphrase strength indicator
        inputPassphrase.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                updateStrength(s?.toString() ?: "")
            }
        })

        // Saved keys spinner
        loadSavedKeys()

        // Call button
        btnCall.setOnClickListener {
            val peerId = inputDeviceId.text.toString().trim()
            val passphrase = inputPassphrase.text.toString().trim()

            if (peerId.isEmpty()) {
                inputDeviceId.error = getString(R.string.error_empty_id)
                return@setOnClickListener
            }
            if (passphrase.isEmpty()) {
                inputPassphrase.error = getString(R.string.error_empty_passphrase)
                return@setOnClickListener
            }

            withMicPermission {
                callManager.setPassphrase(passphrase)
                callManager.makeCall(peerId)
                statusText.text = "Calling $peerId…"
            }
        }
    }

    override fun onResume() {
        super.onResume()
        loadSavedKeys()
        statusText.text = ""
    }

    private fun updateStrength(pass: String) {
        if (pass.isEmpty()) {
            strengthLabel.text = ""
            strengthBar.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.md_theme_dark_outline))
            strengthBar.scaleX = 1.0f
            return
        }

        val result = com.securevoice.crypto.PassphraseValidator.validate(pass)

        val (color, label, widthFraction) = when (result.level) {
            com.securevoice.crypto.PassphraseValidator.StrengthLevel.WEAK -> Triple(
                ContextCompat.getColor(requireContext(), R.color.strength_weak),
                "${getString(R.string.strength_weak)} ${com.securevoice.crypto.PassphraseValidator.entropyLabel(result.entropyBits)}",
                0.25f
            )
            com.securevoice.crypto.PassphraseValidator.StrengthLevel.FAIR -> Triple(
                ContextCompat.getColor(requireContext(), R.color.strength_medium),
                "Fair ${com.securevoice.crypto.PassphraseValidator.entropyLabel(result.entropyBits)}",
                0.50f
            )
            com.securevoice.crypto.PassphraseValidator.StrengthLevel.GOOD -> Triple(
                ContextCompat.getColor(requireContext(), R.color.strength_medium),
                "Good ${com.securevoice.crypto.PassphraseValidator.entropyLabel(result.entropyBits)}",
                0.75f
            )
            com.securevoice.crypto.PassphraseValidator.StrengthLevel.STRONG -> Triple(
                ContextCompat.getColor(requireContext(), R.color.strength_strong),
                "${getString(R.string.strength_strong)} ${com.securevoice.crypto.PassphraseValidator.entropyLabel(result.entropyBits)}",
                1.0f
            )
        }

        strengthBar.setBackgroundColor(color)
        strengthBar.scaleX = widthFraction
        strengthBar.pivotX = 0f
        strengthLabel.text = label
        strengthLabel.setTextColor(color)

        // Show warnings via tooltip on the strength label
        if (result.warnings.isNotEmpty()) {
            strengthLabel.text = "${strengthLabel.text} ⚠"
            strengthLabel.setOnClickListener {
                Toast.makeText(context, result.warnings.joinToString("\n"), Toast.LENGTH_LONG).show()
            }
        } else {
            strengthLabel.setOnClickListener(null)
        }
    }

    private fun loadSavedKeys() {
        val prefs = requireContext().getSharedPreferences("saved_key_aliases", Context.MODE_PRIVATE)
        val aliases = prefs.getStringSet("aliases", emptySet())?.toList()?.sorted() ?: emptyList()
        val items = listOf("(none)") + aliases
        val adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_dropdown_item, items)
        spinner.adapter = adapter
    }

    private fun withMicPermission(action: () -> Unit) {
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            action()
        } else {
            pendingAction = action
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}

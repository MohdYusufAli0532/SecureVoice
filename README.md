# 🛡️ SecureVoice

**Encrypted peer-to-peer VoIP for Android** — two users share a passphrase,
and only matching passphrases produce clear audio. Wrong key = alien/garbled noise.

> *"If you can hear me clearly, our keys match."*

---

## 📋 What It Does

SecureVoice is a voice calling app where encryption is **mandatory and
user-visible**. There is no server that can listen in — audio is encrypted
end-to-end with a shared passphrase that never leaves the device.

### Key Features

| Feature | Description |
|---------|-------------|
| **AES-256-GCM per-frame encryption** | Every 20ms audio frame is independently encrypted |
| **PBKDF2-SHA256 key derivation** | 100,000 iterations from a user-entered passphrase |
| **Wrong-key = alien audio** | Garbled encrypted bytes play as noise — no silent failure |
| **Android Keystore integration** | Saved keys are wrapped by hardware-backed master key |
| **Panic wipe** | One-tap destruction of all saved key material |
| **Screenshot prevention** | `FLAG_SECURE` on all screens — no screenshots, no screen recording |
| **Root detection** | Warns users if the device is rooted (higher risk) |
| **Firebase signaling** | Call setup metadata only — no secrets on the wire |
| **UDP audio transport** | Low-latency real-time audio delivery |

---

## 🏗️ Architecture

```
┌──────────────────────────────────────────────────────┐
│                  SecureVoice App                     │
├──────────┬──────────┬──────────┬─────────────────────┤
│  UI      │  Crypto  │ Network  │  Signaling          │
│          │          │          │                     │
│ Dialer   │ KeyMgr   │ UDP      │ Firebase RTDB       │
│ Keys     │ AES-GCM  │ Stream   │ (call setup only)   │
│ Settings │ PBKDF2   │ Manager  │                     │
│ Calls    │ SecStr   │          │ Salt, IPs, status   │
└──────────┴──────────┴──────────┴─────────────────────┘
                  │
                  ▼
     ┌─────────────────────────┐
     │   Android Keystore      │
     │   (Hardware-backed TEE) │
     └─────────────────────────┘
```

### Data Flow

```
User A enters passphrase ──► PBKDF2(passphrase, salt) ──► AES-256 key
                                       │
                                 salt (16 bytes)
                                       │
                            Firebase RTDB (signaling)
                                       │
                                 salt (16 bytes)
                                       │
User B enters SAME passphrase ► PBKDF2(passphrase, salt) ──► SAME AES-256 key

Audio frame ──► AES-256-GCM encrypt ──► UDP packet ──► AES-256-GCM decrypt ──► Speaker
```

---

## 🔧 How to Build from Source

### Prerequisites

- Android Studio Hedgehog (2024.1+) or newer
- JDK 17
- Android SDK 35 (API 35)
- A Firebase project with Realtime Database enabled

### Steps

```bash
# 1. Clone the repository
git clone https://github.com/yourname/SecureVoice.git
cd SecureVoice

# 2. Set up Firebase
#    - Go to https://console.firebase.google.com
#    - Create a project named "SecureVoice"
#    - Add an Android app with package name: com.securevoice
#    - Download google-services.json
#    - Place it in: app/google-services.json

# 3. Enable Realtime Database
#    - Firebase Console → Build → Realtime Database
#    - Create Database → Start in test mode
#    - Apply security rules (see below)

# 4. Build the APK
./gradlew assembleDebug

# 5. Install on device
./gradlew installDebug
```

### Firebase Security Rules

```json
{
  "rules": {
    "calls": {
      "$callId": {
        ".read": true,
        ".write": true
      }
    },
    "devices": {
      "$deviceId": {
        ".read": true,
        ".write": "auth == null"
      }
    }
  }
}
```

> **Production hardening**: Replace `"auth == null"` with Firebase Auth
> rules to prevent abuse. Add TTL cleanup via Cloud Functions.

---

## 🔐 Security Model

### What IS protected

| Threat | Protection |
|--------|------------|
| **Eavesdropping on audio** | AES-256-GCM encryption — each frame independently encrypted with unique nonce |
| **Key brute-force** | PBKDF2 with 100,000 iterations makes offline brute-force expensive |
| **Server compromise** | Firebase only carries salt + IPs + call status — never the passphrase or key |
| **Shoulder surfing** | Passphrase field uses `inputType=textPassword`, show/hide toggle |
| **Screenshots / recording** | `FLAG_SECURE` on all Activities |
| **Lost device** | Saved keys encrypted by hardware-backed Android Keystore master key |
| **ADB backup extraction** | `android:allowBackup="false"` in manifest |
| **Key material in memory** | Explicit zeroization of byte arrays after call ends |
| **Rooted device** | Warning displayed — user informed of elevated risk |

### What is NOT protected

| Threat | Why Not |
|--------|---------|
| **Weak passphrase** | User chooses the passphrase — we warn but can't enforce |
| **Compromised device** | If malware has root access, it can read audio before encryption |
| **Network metadata** | IP addresses and call timing are visible to network observers |
| **Passphrase sharing** | Users must share the passphrase out-of-band — we can't help with that |
| **Man-in-the-middle on signaling** | Firebase RTDB doesn't authenticate callers — a MITM could inject a different salt |
| **Quantum computing** | AES-256 is quantum-resistant for Grover's algorithm, but PBKDF2 is not post-quantum |
| **Denial of service** | No rate limiting on Firebase signaling in test mode |
| **Audio codec attacks** | Raw PCM is used — no codec vulnerabilities, but also no compression |

---

## 📱 Screens

| Screen | Purpose |
|--------|---------|
| **📞 Dialer** | Enter friend's device ID + passphrase → call |
| **🔑 Keys** | Save/delete named key pairs, panic wipe |
| **⚙️ Settings** | Device ID, UDP port, alien mode style |
| **📞 Incoming Call** | Accept/reject with ringtone + vibration |
| **🔒 Active Call** | Timer, secure/alien badge, mute/speaker/end |

---

## 📂 Project Structure

```
app/src/main/java/com/securevoice/
├── crypto/
│   ├── KeyManager.kt              # PBKDF2 derivation + Keystore storage
│   ├── AudioEncryptionManager.kt   # AES-256-GCM per-frame encrypt/decrypt
│   ├── SecureString.kt             # Zeroizable string wrapper
│   └── PassphraseValidator.kt      # Entropy + dictionary checking
├── network/
│   ├── UDPStreamManager.kt         # UDP audio sender/receiver
│   └── AlienModeManager.kt         # Frequency inversion effect
├── audio/
│   └── AudioPipelineManager.kt     # AudioRecord/AudioTrack loopback
├── security/
│   ├── SecurityUtils.kt            # FLAG_SECURE, zeroize helpers
│   └── RootDetector.kt             # Basic root detection
├── signaling/
│   ├── SignalingClient.kt          # Firebase RTDB operations
│   ├── CallManager.kt              # Call orchestration
│   └── CallRequest.kt              # Call metadata data class
└── ui/
    ├── MainActivity.kt             # Bottom nav host
    ├── IncomingCallActivity.kt     # Incoming call screen
    ├── ActiveCallActivity.kt       # In-call screen
    ├── fragments/
    │   ├── DialerFragment.kt
    │   ├── KeysFragment.kt
    │   └── SettingsFragment.kt
    └── adapters/
        └── SavedKeyAdapter.kt
```

---

## ⚠️ Known Limitations

1. **In-memory key storage**: Saved key blobs use an in-memory `MutableMap`.
   Production should use `EncryptedSharedPreferences` or an encrypted Room DB.

2. **No authentication**: Firebase signaling uses test-mode rules. Production
   needs Firebase Auth to prevent unauthorized call initiation.

3. **No SRTP**: Audio uses raw UDP + AES-GCM (custom framing). Standard
   SRTP/SRTP-GCM would be better for interoperability.

4. **No NAT traversal**: Both devices must be on the same network or have
   port forwarding configured. Production needs STUN/TURN/ICE.

5. **No push notifications**: The app must be running to receive calls.
   Production needs FCM (Firebase Cloud Messaging) for background delivery.

6. **32-bit PCM at 16kHz**: No audio codec (Opus) — raw PCM uses more
   bandwidth (~256 kbps) than necessary.

7. **Passphrase out-of-band**: Users must agree on a passphrase through a
   separate secure channel. The app doesn't help with key exchange.

---

## 📜 License

This project is provided as-is for educational purposes. Use at your own risk.
The authors make no guarantees about the cryptographic security of this software.

---

## 🙏 Credits

- **Encryption**: Java Cryptography Architecture (JCA) — javax.crypto
- **Key Storage**: Android Keystore (TEE/StrongBox)
- **Signaling**: Firebase Realtime Database
- **UI**: Material Design 3 for Android
- **Audio**: Android AudioRecord / AudioTrack APIs

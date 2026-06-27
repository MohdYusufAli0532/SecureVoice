# SecureVoice — Threat Model

## Overview

SecureVoice is a peer-to-peer encrypted VoIP app that uses a **pre-shared
passphrase** as the root of trust. Both parties must know the same passphrase
before the call. The app derives an AES-256 key from this passphrase using
PBKDF2-SHA256 and encrypts every audio frame independently with AES-256-GCM.

This document describes what attacks SecureVoice protects against, what it
doesn't, and the assumptions the security model relies on.

---

## Trust Model

```
┌─────────────────────────────────────────────┐
│             Trust Boundary                  │
│                                             │
│  User A's Device         User B's Device    │
│  ┌──────────────┐       ┌──────────────┐    │
│  │ Passphrase   │       │ Passphrase   │    │
│  │ (in memory)  │       │ (in memory)  │    │
│  │      ↓       │       │      ↓       │    │
│  │ PBKDF2+salt  │       │ PBKDF2+salt  │    │
│  │      ↓       │       │      ↓       │    │
│  │ AES-256 key  │       │ AES-256 key  │    │
│  │      ↓       │       │      ↓       │    │
│  │ Encrypt      │ UDP   │ Decrypt      │    │
│  │ audio frame ─┼───────┼─► audio      │    │
│  └──────────────┘       └──────────────┘    │
│                                             │
│  UNTRUSTED: Network, Firebase, Peer's WiFi  │
└─────────────────────────────────────────────┘
```

**Root of trust**: The shared passphrase, exchanged out-of-band.

---

## Attacks PROTECTED Against

### 1. Passive Eavesdropping (Network Sniffing)
- **Threat**: Attacker captures UDP packets on the WiFi network.
- **Protection**: Each audio frame is AES-256-GCM encrypted. Without the key,
  captured packets are indistinguishable from random noise.
- **Strength**: 256-bit AES — no known practical attack.

### 2. Key Brute-Force (Offline Dictionary Attack)
- **Threat**: Attacker captures salt (from signaling) and encrypted audio,
  then tries to brute-force the passphrase offline.
- **Protection**: PBKDF2 with 100,000 iterations. For a 12-character
  passphrase with mixed case + digits (~71 bits entropy), brute-force
  requires ~2^71 × 100,000 PBKDF2 iterations — computationally infeasible.
- **Weakness**: Short or dictionary passphrases are vulnerable. The app warns
  but cannot enforce.

### 3. Firebase Server Compromise
- **Threat**: Attacker gains read access to Firebase RTDB.
- **What they see**: call_id, caller/callee device IDs, IP addresses, salt
  (Base64), call status, timestamps.
- **What they DON'T see**: passphrase, derived key, audio content.
- **Result**: Attacker learns who called whom and when, but cannot decrypt audio.

### 4. Device Theft (Locked Device)
- **Threat**: Attacker steals device but cannot unlock it.
- **Protection**: Saved keys are encrypted by Android Keystore master key,
  which requires device unlock to access. TEE/StrongBox prevents extraction
  even with physical access to flash storage.

### 5. Screenshot/Screen Recording
- **Threat**: Malware or accessibility service tries to capture the screen.
- **Protection**: `FLAG_SECURE` on all Activities. Android prevents screenshots,
  screen recording, and app-switcher thumbnails.

### 6. ADB Backup Extraction
- **Threat**: Attacker connects via USB and runs `adb backup`.
- **Protection**: `android:allowBackup="false"` prevents backup of app data.

---

## Attacks NOT Protected Against

### 7. Compromised/Rooted Device
- **Threat**: Malware with root access reads audio from AudioRecord before
  encryption, or reads the decrypted key from process memory.
- **Mitigation**: Root detection warns the user, but cannot prevent a
  determined attacker with root access.
- **Risk**: HIGH if device is compromised.

### 8. Man-in-the-Middle on Signaling
- **Threat**: Attacker intercepts Firebase signaling and replaces the salt
  with their own. Both parties derive different keys — call fails (alien mode)
  but attacker could relay audio if they know the passphrase.
- **Mitigation**: Key fingerprint is displayed on both devices. Users can
  verbally verify the 8-character fingerprint matches.
- **Risk**: LOW if users verify fingerprints. HIGH if they don't.

### 9. Weak Passphrase
- **Threat**: User chooses "password123" as their passphrase.
- **Mitigation**: PassphraseValidator shows entropy estimate, warns about
  dictionary words, recommends 12+ characters.
- **Risk**: MEDIUM — ultimately the user's responsibility.

### 10. Traffic Analysis / Metadata
- **Threat**: Network observer sees UDP packet timing and sizes, revealing
  that a VoIP call is happening between two IP addresses.
- **Mitigation**: None — UDP packet patterns are inherently visible.
- **Risk**: LOW for most threat models, HIGH for targeted surveillance.

### 11. Replay Attack
- **Threat**: Attacker records encrypted UDP packets and replays them.
- **Protection**: AES-GCM nonce uniqueness per frame. Replayed frames will
  have duplicate nonces and should be rejected (implementation-dependent).
- **Current status**: The receiver does not explicitly check for nonce reuse.
  This is a known gap.

### 12. Denial of Service
- **Threat**: Attacker floods the device with UDP packets or spams Firebase
  with fake call requests.
- **Mitigation**: None currently. Production needs rate limiting and Firebase
  Auth.

---

## Assumptions

1. **Passphrase is shared securely**: Users exchange the passphrase through
   a separate, trusted channel (in person, encrypted messenger, etc.).

2. **Device is not compromised**: The app assumes the Android OS and hardware
   are trustworthy. A rooted or malware-infected device invalidates all
   security guarantees.

3. **Both users run the same version**: Protocol changes between versions
   could cause compatibility issues.

4. **Network delivers UDP packets**: Both devices must have direct IP
   connectivity (same LAN, port forwarding, or VPN).

---

## Security Audit Checklist

| Check | Status |
|-------|--------|
| Passphrase never transmitted over network | ✅ Verified |
| Only salt transmitted via Firebase signaling | ✅ Verified |
| Key material zeroed after call ends | ✅ KeyManager.zeroizeKey() |
| PBEKeySpec.clearPassword() called | ✅ In deriveKey() finally block |
| SecureRandom used for salt generation | ✅ |
| SecureRandom used for GCM nonce | ✅ Via Cipher.init() default |
| FLAG_SECURE on all Activities | ✅ MainActivity, IncomingCall, ActiveCall |
| allowBackup=false in manifest | ✅ |
| R8/ProGuard enabled for release | ✅ isMinifyEnabled = true |
| Debug logs stripped in release | ✅ ProGuard -assumenosideeffects |
| Crypto exceptions don't leak key material | ✅ Caught and re-thrown as SecurityException |
| No hardcoded keys or secrets in source | ✅ |
| Root detection warning | ✅ RootDetector on app launch |

---

## Recommendations for Production

1. **Add Firebase Authentication** to prevent unauthorized signaling access.
2. **Implement SRTP** instead of custom AES-GCM framing for interoperability.
3. **Add STUN/TURN/ICE** for NAT traversal.
4. **Use Opus codec** to reduce bandwidth from ~256kbps to ~16kbps.
5. **Add certificate pinning** if using HTTPS for any API calls.
6. **Implement nonce tracking** on the receiver to detect replay attacks.
7. **Move to EncryptedSharedPreferences** for persistent key blob storage.
8. **Add FCM push notifications** for background call delivery.
9. **Consider SAS (Short Authentication String)** for MITM protection.
10. **Run an independent security audit** before public release.

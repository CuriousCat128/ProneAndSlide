# Changelog

## 1.0.2 — 2026-11-28

### Better Combat

- Prone and slide attacks play their own animation set. All 22 Better Combat attack animations have posture-specific variants: the body holds the crawl or slide pose and the striking arms work along the ground.
- The prone set animates head and legs on every attack, and five one-handed clips carry reworked arm poses.
- Playback stays inside Better Combat, so combo order, cooldowns, dual-wield hand mirroring and first-person animations are unchanged.
- Better Combat remains optional; without it the mod behaves as before.

### Camera

- View bobbing rate cap for the camera and first-person hands. Swing rate stops rising at a configurable movement speed, so boosted movement no longer turns the bob into a strobe.
- View bobbing amplitude multiplier for the camera and held items, with vanilla as 1.0.
- Slide view bounce: a short vertical camera dip at slide start with adjustable depth.
- TaCZ: first-person gun walk and run animation keeps its cadence at high movement speed.
- DoubleTime: the High Ready gun pose fades out while prone or sliding.

### Interface

- In-game settings screen for all client options, opened with Alt plus the settings key. Cloth Config is optional; without it the key shows an explanation screen and `config/proneandslide-client.toml` stays editable.
- Motion readout overlay for movement state, useful for bug reports.
- Key binds: Toggle Prone (Left Ctrl), Open Settings (Alt + P), Motion Readout (F6).

### Fixed

- Saving the client config no longer fails when a server-synced config is present, fixing settings sync in multiplayer sessions with several players.
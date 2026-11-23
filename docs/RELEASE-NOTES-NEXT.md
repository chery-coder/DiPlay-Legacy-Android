# DiPlay next release notes

Changes through DiPlay 0.2.14 are documented in [0.2.14 release notes](RELEASE-NOTES-0.2.14.md). Measured checks are in [VALIDATION.md](VALIDATION.md). Device acceptance and remaining failure families are tracked in [connection reliability validation](CONNECTION_RELIABILITY.md).

## Unreleased

### Security and privacy

- **Embedded map access:** the exported map service now accepts `ATTACH` only from launchers (HOME-category apps), platform components, apps signed like DiPlay and, on debuggable builds, other debuggable apps. Other callers get `not_allowed`, before anything about the driver's sharing setting is revealed. See [Who may attach](LAUNCHER_INTEGRATION.md#who-may-attach).
- **Root hostapd hotspot, input:** a hotspot name or password containing a line break or any other control character is rejected, in Settings, in the runtime configuration and in `HostapdConfig`. Both values are written into a file hostapd reads as root, so a line break could add directives. The password limit is now counted in bytes, as hostapd does. New strings in all seven languages.
- **Root hostapd hotspot, leftovers:** the staged copy of the configuration is deleted as soon as it has been handed over, and the configuration, logs and lease state are removed when the hotspot stops or fails to start.
- **Root hostapd hotspot, process cleanup:** only processes whose name is exactly `hostapd` or `dnsmasq` are killed, no longer every process whose line merely contains the word.

### Reliability

- **Root hostapd hotspot:** a failed or cancelled start now stops what it started, and restores Wi-Fi if the backend had switched it on. Closing a hotspot that never started no longer kills the unit's own processes or takes `wlan0` down.
- **Bluetooth reset:** the adapter is always switched back on after the reset turned it off, including when the start is cancelled or interrupted while waiting. Before, it could stay off.

### Android mode

- **CarLife and the in-house AAP stack are back:** both were deleted together with the rest of the hand-written Android stack and have been restored from `ca16bb5^` on 2026-11-09. CarLife keeps `wired = true, exposed = false` — six channels, frame layer and 25 unit tests are in the tree, but there is still no screen, so the settings page must not offer it. The in-house AAP stack gets a manual entry, Settings → Connection → "Open the Android Auto desktop", which listens on the `adb forward` port next to the DiAuto receiver that starts by itself on USB. The ADB mirroring path and the old `aa` TCP fallback stay deleted; only the shared ADB transport came back, because `CarLifeAdbSession` needs it. `PhoneLinkProtocol` still separates `available`, `wired` and `exposed`, so a protocol cannot be listed while its code is missing, and `wiredButHidden()` is what lists CarLife. Design records and the remaining work are in [phone link protocols](PHONE_LINK_PROTOCOLS.md).
- **The update check no longer covers the settings page:** a release found by the automatic check appears as one row inside About ("v0.3.16 is available · Tap to view") instead of a dialog over the page a driver just opened. The dialog is still there for a manual check and for someone who taps the row. [Emulator log](AA_M5_EMULATOR_VALIDATION.md).
- **The receiver follows DiPlay's language:** below Android 13, DiPlay's language lives in `diplay/app_language` while the receiver read DiAuto's own `settings/app-language`, so the settings page could be Chinese while the projection screen stayed in the system language. It now reads DiPlay's choice first.
- **The experimental switch moved to Advanced:** the Android mode toggle and its status line left the connection flow for Advanced → Advanced connection, where AGENTS.md puts experimental controls. With the toggle off nothing from the receiver initialises.
- **The starting screen no longer spins forever:** with no phone connected, the projection screen replaces the endless "Android Auto is starting…" spinner after 12 seconds with a "No phone connected" hint, the checks to make (USB cable, AARE installed and trusted, Android mode on) and a Back button that is visible from the start. A real first frame cancels the timeout and hides the button as before. [Emulator log](AA_M5_EMULATOR_VALIDATION.md).

### Documentation

- [Auto-update](AUTO_UPDATE.md#testing-a-build-before-everyone-gets-it--先给测试用户的预发布): how to publish a pre-release so neither update path offers it.

### Not changed in this batch

- `UsbAutoConfirmService` still decides from the dialog text. Tying it to DiPlay's own requests would stop it working for prompts the system raises on USB attach, so that needs device testing first.
- `usesCleartextTraffic`, the update mirrors and the broad permission list are unchanged: each is relied on by a feature (LAN remote MFi over HTTP, mirrors for users without direct GitHub access, overlay/usage-access map card).

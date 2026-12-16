# Credentials and release packaging

Public release distribution has resumed at the maintainer's request. The APK intentionally bundles the experimental accessory certificate and matching key described in docs/THIRD_PARTY_NOTICES.md. Anyone with the APK can extract them. Local compilation, Git history removal and obfuscation do not make a bundled shared key confidential or revoke previous copies.

The public Git tree and corresponding source archive exclude local CarPlay and HiCar identities and Android release-signing secrets. CI runs `scripts/check_public_tree.py`. The one public Android Auto TLS fixture imported from DiAuto in c870d8e7 is pinned by exact path and SHA-256 after CRLF normalization. This shared protocol fixture is public and provides no per-installation identity. Replacing it, copying it elsewhere or adding a new private key fails the check.

A normal debug build excludes local runtime identities and the optional ICCOA SDK, even on the signing machine. Release and explicitly requested standalone car-test builds accept only the selected offline-mfi key and certificate and, when available, the HiCar identity JSON. The optional ICCOA SDK is added separately. These distributed assets can be extracted by recipients.

The Android APK-signing key is separate, stays local and is never bundled in the APK. Current acceptance of the experimental accessory identity does not establish Apple certification or guarantee future compatibility.

Because the accessory identity is shared by every installed copy, Apple could stop accepting it at any time, which would break authentication for all installations at once; there is no per-user fallback identity. Locally provisioned identities and optional vendor SDK files are excluded from the source archive.

# Update integrity

Update discovery tries the GitHub API and Atom feed first. If both fail, DiPlay requests the Gitee release and attachment metadata. A GitHub release uses the official checksum URL first and can fall back to ghproxy.net or gh-proxy.com. The APK prefers these relays and then tries GitHub directly. A Gitee release uses its Gitee attachments directly. HTTPS redirects remain restricted to approved hosts. Old Android versions use bundled roots and Conscrypt TLS 1.2.

A checksum detects corruption. A relay serving both files is not an independent source of authentication. Before installation, DiPlay also requires a matching package name, the exact release version, a higher version code and the same signing certificates as the installed app. Cancellation stops the current request and prevents further mirror attempts.

# Diagnostic storage

Crash summaries retain exception classes and bounded stack frames in app-private storage. The app omits raw exception messages and thread names and includes the sanitized history when the driver exports diagnostics. Older versions may have left a separate diplay_crash.log on shared storage. Review it before sharing or removing it.

# Intentional trust decisions

- The USB lockdown channel to the iPhone uses a trust manager that accepts any certificate. That is intentional: lockdown runs over the paired USB link and trust comes from the pairing record, not from a certificate chain.
- Cleartext HTTP is enabled app-wide in the manifest. The audited HTTP-stack consumers are the updater (HTTPS only, allowlisted hosts) and the optional remote MFi client, which refuses plain HTTP beyond local addresses (see docs/PRIVACY.md). The CarPlay transports themselves are raw-socket LAN protocols and do not consult this flag; it is retained for vendor HTTP behaviors on legacy ROMs and narrowed here to the consumers above rather than removed blind.
- Two components are exported because other software must reach them: MapEmbedService refuses bind requests unless the driver enabled launcher map sharing, and revokes live embeds when it is turned off; AdbClusterActivity finishes immediately unless the ADB cluster feature is enabled and the launch carries its token. The USB auto-confirm accessibility service only observes the four system packages in its configuration and only clicks inside the system USB permission window it is tracking.

Review diagnostic reports before posting. Never include credentials or pairing records in public issues. Use GitHub private vulnerability reporting for sensitive findings.

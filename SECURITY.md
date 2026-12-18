# Security

Folio keeps research notes, so a flaw that exposes or destroys them matters more than most bugs. Please report one privately.

## Reporting a vulnerability

Use GitHub's private reporting on this repository: **Security → Report a vulnerability**. Do not open a public issue, and do not include real notes, papers or keys in the report. A made-up library that shows the problem is enough.

Useful to include: the Folio version or commit, the platform, what an attacker needs (same Wi-Fi network, a crafted file, physical access), and the steps.

This is a preview maintained in spare time. There is no bounty and no promised response time. Fixes are released as source first.

## What is in scope

- Reading, changing or deleting a library without the owner's action: through the pairing listener, a crafted `.folio` archive, PDF or Markdown file, a link, or another app on the device.
- Getting a stored credential (pairing secret, API key, sign-in token) off a device.
- Anything that sends note content off a device without an explicit action by the user.

## Known limits of this preview

These are documented behaviour, not vulnerabilities. Reports that improve on them are welcome.

- Libraries, backups and `.folio` archives are not encrypted by Folio. They rely on the device's own storage encryption.
- A paired Mac listens for its tablet on TCP port 48528 on every IPv4 interface. Connections from addresses outside private ranges are closed, and everything else is TLS 1.3 with a pinned certificate and a shared secret, but a device on the same network can hold the two connection slots open and delay sync.
- The tablet authenticates the Mac by certificate fingerprint. The Mac authenticates the tablet by a secret exchanged at pairing, not by a client certificate.
- A pairing invitation (QR code or text) is a bearer secret for five minutes. Anyone who sees it in that time can pair in your place.

How data is stored and what crosses the network is described in [PRIVACY.md](PRIVACY.md) and [docs/sync.md](docs/sync.md).

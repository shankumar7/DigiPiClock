# Contributing

Issues and pull requests are welcome.

## Principles
- **Plain files.** One HTML page, Python standard library, shell. Add a dependency only when there is no reasonable alternative.
- **Optional means optional.** The clock must work when a device, drive or account is missing or offline.
- **No secrets, no personal details.** Settings live in `~/.config/digipi/` and `/etc/digipi/`, never in the repository.
- **Never destroy data.** Setup must not format or delete without an explicit, separate step and confirmation.

## Before opening a pull request
```bash
for f in monitor display google_agenda home tv presence desk_monitor remote; do python3 "$f.py" --selftest; done
```
Check interface changes at **800x480** with the fonts a Raspberry Pi has installed.
Say what you tested on real hardware and what you did not.

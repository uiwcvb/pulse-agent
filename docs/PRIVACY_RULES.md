# Privacy & Zero-Leak Iron Rules

This document defines the **non-negotiable privacy and repository hygiene rules** for `proactive-personal-agent`. Every contributor and AI coding agent MUST follow these rules on every change.

## 1. Never Commit Real User Data or PII
- **Forbidden**: real chat transcripts, real email addresses, real SMS/email OTP codes, real medical/prescription/health details, real financial/brokerage/exchange account numbers or suffixes, real personal identity/location details, real phone hardware models/serials, or real travel routes/station names in code, tests (`server/tests/`), or docs (`docs/`).
- **Required**: use 100% synthetic placeholders:
  - Domains & emails: `example.com`, `example.org`, `example.invalid`, `user@example.com`, `your-pulse-server.example.com`
  - IP addresses: loopback (`127.0.0.1`), RFC 1918 private addresses, or RFC 5737 documentation blocks (`192.0.2.0/24`, `198.51.100.0/24`, `203.0.113.0/24`)
  - Devices & stations: `TestBrand` / `TestPhone-X1`, generic station labels (`东站`, `南站`, `西站`, `北站`)
  - Credentials & test fixtures: `demo_user_2026`, `TestPass#9876`, synthetic everyday items (e.g., vitamin D3, DemoBooks-42)

## 2. Never Hardcode Public Infrastructure or Local Absolute Paths
- **Forbidden**:
  - Public IPv4/IPv6 addresses in either bare form (`a.b.c.d`) or regex-escaped form (`a\.b\.c\.d`)
  - Private hostnames, private relay/service names, SSH host aliases, jump hosts, or personal node prefixes
  - Local Windows or macOS absolute filesystem paths (`<drive>:\Users\<username>\...`, `<drive>:\<personal-dir>\...`, `file:///<drive>:/...`, `/Users/<username>/...`)
- **Required**:
  - Inject hostnames, SSH targets, and endpoints via environment variables or gitignored files under `private/` (e.g., `private/deploy.json`).
  - Use repository-relative paths in all Markdown documentation and code references.

## 3. Never Commit Secrets, Keys, Databases, or Build Artifacts
- Keep `.env`, `private/`, `*.pem`, `*.key`, `*.jks`, `*.keystore`, `*.p12`, `*.pfx`, `*.db`, `*.sqlite`, `*.sqlite3`, `*.bak`, `*.apk`, `*.tar.gz`, `*.zip`, `data/`, `.pytest_cache/`, and `ssh_config` strictly out of Git tracking (enforced in `.gitignore`).
- In unit tests that verify secret redaction (e.g., API keys or PEM headers), construct dummy values dynamically via string concatenation rather than embedding raw live-format tokens.

## 4. Mandatory Pre-Commit Verification Gate
Before every `git commit` or `git push`, run and verify 100% pass:

```bash
pytest server/tests/test_no_toxic_limits_guard.py
python scripts/verify_codebase_map.py
```

`server/tests/test_no_toxic_limits_guard.py` scans **all tracked text files across the entire repository** (including `server/`, `server/tests/`, `scripts/`, `docs/`, `desktop/`, `android/app/src/main/`, and root `*.md`) for banned symbols, bare/escaped public IPv4s, non-example emails, local absolute paths, live API keys, and private infrastructure markers.

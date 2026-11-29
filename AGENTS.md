# Repository instructions

- `VARESA_SPECIFICATION.md` is authoritative for product requirements. Read it completely before substantial project work.
- `DISCOVERY_POLICY.md` is authoritative for discovery ratios, AI provenance, source approval, attribution, and media rights. Read it with the specification before substantial discovery work.
- Preserve existing functionality and tests. Never silently weaken requirements or remove working features to simplify implementation.
- Keep provider pagination cursors, rate limits, retry rules, cache policies, and failures provider-specific. Do not introduce global offset pagination or let one provider's failure erase another provider's results.
- Do not integrate prohibited or unapproved providers. Never invent media, creator/licence details, provenance, or permissions.
- Do not stage or commit `VARESA_AUDIT_REPORT.md`.
- Work incrementally, inspect relevant files first, and run the repository's available checks plus `git diff --check` before proposing a commit. Do not claim a build or test passed unless it ran successfully.
- Android CI uses JDK 17, Gradle 8.9, and Android SDK 35; use the GitHub Actions workflow when the local Android toolchain is unavailable.
- Preserve unrelated working-tree changes. Do not commit or push unless the user explicitly asks.

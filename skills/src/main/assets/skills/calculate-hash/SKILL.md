---
name: calculate-hash
description: Calculate the SHA-1, SHA-256, SHA-384 or SHA-512 hash of a text.
---

# Calculate a hash

Never write a hash from memory. Call the `run_js` tool with:

- script: `index.html`
- data: a JSON string with the fields
  - `text`: the exact text to hash
  - `algorithm`: `SHA-1`, `SHA-256`, `SHA-384` or `SHA-512`. Use `SHA-256` when the user names none.

Give the user the hash exactly as it comes back.

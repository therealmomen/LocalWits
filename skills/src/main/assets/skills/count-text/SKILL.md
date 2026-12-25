---
name: count-text
description: Count letters, words, lines or how often something occurs in a text, reverse a text, or sort its lines.
---

# Count and change text

Counting letters by yourself goes wrong. Call the `run_js` tool with:

- script: `index.html`
- data: a JSON string with the fields
  - `text`: the exact text
  - `find`: optional, a letter or word whose occurrences are counted

The result has all counts, the reversed text and the sorted lines. Tell the user only what they asked for.

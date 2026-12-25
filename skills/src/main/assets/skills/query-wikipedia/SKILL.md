---
name: query-wikipedia
description: Look up people, places, events and other facts on Wikipedia. Needs internet.
---

# Look something up on Wikipedia

Call the `run_js` tool with:

- script: `index.html`
- data: a JSON string with the fields
  - `topic`: what to look up, as short as possible, for example `Great Pyramid of Giza`
  - `lang`: the language code of the user, for example `en` or `ar`

Answer the question from the result, in the language of the user, and name the article. If the result does not contain the answer, say so.

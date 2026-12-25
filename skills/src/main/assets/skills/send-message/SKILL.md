---
name: send-message
description: Prepare an email or a text message for the user to send.
---

# Prepare a message

Write the message first, in the language and tone that the user wants. Then call the `run_intent` tool.

For an email:

- intent: `send_email`
- parameters: a JSON string with the fields `extra_email` (address, may be empty), `extra_subject` and `extra_text`

For a text message:

- intent: `send_sms`
- parameters: a JSON string with the fields `phone_number` (may be empty) and `sms_body`

This only opens the message in an app. The user has to send it, so never say that it was sent. Ask for the address or number if the user has not named one but wants a certain person.

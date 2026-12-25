---
name: use-phone
description: Do something in other apps or in the settings of this phone, step by step. Needs Shizuku.
---

# Use the phone

This needs the tools `run_shell`, `read_screen`, `tap_screen` and `type_text`. If you do not have them, tell the user to switch on Shizuku on the Agents page, and stop.

1. Prefer a direct way: `change_setting`, or one command with `run_shell`, such as `svc wifi enable`, `cmd bluetooth_manager enable` or `am start -a android.settings.DISPLAY_SETTINGS`.
2. Otherwise open the app with `run_shell` and `monkey -p PACKAGE 1`. Find the package with `list_apps`.
3. Call `read_screen`. It lists what is on the screen with its position.
4. Tap or type, then call `read_screen` again to see what happened. Never tap a position that you have not just read.
5. If the same step fails twice, stop and tell the user what you see.

Never send messages, buy, delete or change accounts unless the user has asked for exactly that.

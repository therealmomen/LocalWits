# LocalWits

Runs language models on your Android phone. Free, no account, no ads, no tracking. Once a model is on the
phone, chats work without internet.

<p>
  <img src="docs/screenshots/chat.jpg" width="240" alt="A chat with a model on the phone that uses the calculator">
  <img src="docs/screenshots/models.jpg" width="240" alt="The list of models, on the phone and online">
  <img src="docs/screenshots/add.jpg" width="240" alt="The menu to add photos, sound and files">
</p>

## What it does

- **Two engines:** llama.cpp for GGUF files (CPU) and LiteRT-LM for `.litertlm` files (GPU or CPU).
- **Chat:** streaming, thinking levels, versions, branches, search, export and import, photos, sound and documents for
  models that understand them, live speed and memory figures.
- **Models:** find and download them from Hugging Face in the app, with filters and a check of the file, or open a file.
  Downloads use several connections, go on where they stopped and never fetch a part twice. Each model shows its technical
  details: architecture, context, memory at your settings, checksum, chat template and your own benchmark.
- **Settings** for all models, one model or one chat; templates, a Prompt Lab and a benchmark.
- **Agents:** the model can use tools. You choose whether it asks every time, only when needed, or never.
  - Tools of the app: time, calculator, state of the phone, web pages, web search (no key needed; Tavily or Brave first with your key), apps, links,
    alarms, timers, clipboard.
  - MCP servers over Streamable HTTP or SSE, with a key, other headers or a sign-in through the browser.
  - Skills in the format of [Google AI Edge Gallery](https://github.com/google-ai-edge/gallery), eight of them built in.
  - Control of the phone through [Shizuku](https://shizuku.rikka.app): shell commands, screen, taps, settings. Off until
    you switch it on.
- **Goals:** hand over a task and the model plans it, works through the steps in the background, tries another way when one
  fails, asks when it needs you and reports in a notification. Goals can repeat hourly, daily or weekly.
- **Sub-agents:** the model splits a task between helpers with a fresh context each. They take turns, as there is one model.
- **Commands:** write `/` for `/btw` (a side question, also during a reply), `/agents`, `/goal`, `/find`, `/fix`,
  `/compact`, `/private` and others, and for your skills.
- **Memory and search:** the model remembers what you tell it to, and finds things in your old chats and your own files.
  Chats can be pinned or private.
- **Troubleshooting:** every error in one place, to copy or share without keys. With your permission the model reads them
  and repairs settings itself.
- **Remote models:** use a model on your computer through any OpenAI-compatible API.
- **Server:** other apps can use the loaded model through the same kind of API, protected by a key.
- **Voice:** speak your message, have replies read aloud. Live talk (experimental): a spoken conversation with a small model of its
  own if you like. The screen shows whether it thinks, searches or reads.
- **Assistant of the phone:** opens over other apps if you choose it in the settings of Android. With your permission it reads the
  screen, calendar and contacts, sets reminders, calls and sends messages.
- **Documents:** reads PDF, Word, Excel and PowerPoint and names the page, sheet or slide; reads the text of scans and photos on the
  phone (English well, Arabic for the gist); makes PDF, Word, Excel and PowerPoint files.
- **Search on the phone** in your documents and chats, with three ways that you switch on and off, alone or together, in the
  settings or with `/engine`: words (the index of SQLite), similar spelling, and meaning, also across languages (sqlite-vec
  with a small model of 121 MB that you download once).
- **Online models** of API services such as Groq, OpenRouter or NVIDIA NIM with your own key, in one list with the models on
  the phone. An icon and a color show in each chat who answers, and the app asks before a chat leaves the phone. Both kinds
  can work at the same time and in the background.
- **Web search** without a key: Mwmbl, Wikipedia and GitHub are asked at the same time and their results merged. When a
  result is clearly about the question, its page is read for the passage that answers. On 20 questions that were not used to
  build it, the answer was in the results 15 times, at 21 KB of internet for each search on average, and up to 69 KB. You.com
  finds more and also needs no key; it is off until you switch it on, as it may train its models with what is searched for.
  With your own key, Tavily or Brave is asked first.
- **Code:** projects in which a model writes, runs and repairs code (HTML and JavaScript), with a canvas to review it.
- **Tokens before you send:** each attached file shows how many tokens it takes, its share of the context and, for services
  with known prices, about what it costs.
- **Privacy switches,** all optional: app lock, local only, questions before something leaves the phone, private chats,
  deletion of old chats.

## Install

1. Download the newest `LocalWits-….apk` from the [releases](https://github.com/therealmomen/LocalWits/releases) on your phone.
2. Open it, and allow your browser or file app to install apps when Android asks.
3. Open the Models page and download a model. For a first try, take one of 1 to 3 GB.

Updates install over the old version and keep your chats and models. Uninstalling deletes them. Each release names the
SHA-256 of its APK, so that you can compare it.

## What you need

Android 12 or newer on a 64-bit ARM phone. 6 GB of memory are enough for small models; 12 GB fit models of about 4 to 8
billion parameters.

## Privacy

Chats, files and settings stay on the phone. The internet is used only for what you ask for: finding and downloading
models, tools and skills that need it, MCP servers, API services and remote models. Keys are encrypted with the Android Keystore.
Speech recognition stays on the phone unless you allow the online one.

The web search sends what is searched for, and as every request your internet address, to its sources. Results come from
[Mwmbl](https://mwmbl.org) (CC BY-NC-SA 4.0), [Wikipedia](https://www.wikipedia.org) (CC BY-SA) and
[GitHub](https://github.com); each reply of the search names them.

A model that may act without asking can be misled by what it reads on web pages or gets from servers. Think twice before
combining "Never ask" with Shizuku.

## Contributors

- [therealmomen](https://github.com/therealmomen): idea, decisions and testing
- [Claude](https://claude.com/claude-code), an AI model by Anthropic: code, tests and texts, written with Claude Code

## License

Free to use, but not open source: see [LICENSE](LICENSE). The licenses of everything inside of the app are in [THIRD_PARTY_NOTICES.txt](THIRD_PARTY_NOTICES.txt) and in
the app under Settings > License. Models have licenses of their own.

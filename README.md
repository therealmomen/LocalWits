# LocalWits

**Private, Capable, Yours**

Runs language models on your Android phone. Free and open source, no account, no ads, no tracking. Once a model is on the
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
  - Tools of the app: time, calculator, state of the phone, web pages, web search (no key needed; or Tavily, Brave, You.com or an MCP server, as you choose), apps, links,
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
- **Web search** without a key: the built-in search asks Mwmbl, Wikipedia and GitHub at once, and by the words of the question
  also tech news, programming and other questions and answers, books, papers, preprints, places, a dictionary, news,
  currency rates, coin prices, weather, sports and health. You can switch each off and add your own sources. "Search with"
  picks the built-in search, Tavily, Brave, You.com (may train on what is searched) or an MCP server. `/usage` shows the
  tool calls of a chat and your Tavily credits. In a chat, models search only when you press **+ → Search the web** (or use `/research` or `/agents`); live talk searches as it sees fit.
- **Code:** projects in which a model writes, runs and repairs code (HTML and JavaScript), with a canvas to review it.
- **Tokens before you send:** each attached file shows how many tokens it takes, its share of the context.
- **Privacy switches,** all optional: app lock, local only, private chats,
  deletion of old chats.

## How it compares

Other good apps run models on a phone too. This table is from 25 December 2026 and comes from their own project pages, Google's blog
and searches in their source code; the other apps were not tested side by side. "–" means: not found there, which is not proof that it
is missing. Corrections are welcome as an issue.

| | **LocalWits** | [AI Edge Gallery](https://github.com/google-ai-edge/gallery) | [PocketPal](https://github.com/a-ghorbani/pocketpal-ai) | [Off Grid](https://github.com/off-grid-ai/OGAM) | [SmolChat](https://github.com/shubham0204/SmolChat-Android) | [MNN Chat](https://github.com/alibaba/MNN/tree/master/apps/Android/MnnLlmChat) |
|---|---|---|---|---|---|---|
| License | GPL 2 or later | Apache 2.0 | MIT | MIT | Apache 2.0 | Apache 2.0 |
| Price | Free | Free | Free; Plus is a one-time purchase in the stores, included in the APK on GitHub | Free; Pro $119 once or $7.99 a month | Free | Free |
| iPhone | No | Yes | Yes | Yes | – | Yes |
| Model files | GGUF and LiteRT | LiteRT | GGUF | GGUF | GGUF | MNN |
| Graphics chip | LiteRT models only | Yes | Adreno only (OpenCL); also Hexagon NPU | Adreno only (OpenCL); Hexagon NPU experimental | Vulkan | OpenCL |
| Makes images | No | – | – | Yes | – | Yes |
| Tools the model can call | Yes | Yes | Yes | Yes | – | – |
| MCP servers | Yes | [Experimental](https://developers.googleblog.com/a-smarter-google-ai-edge-gallery-mcp-integration-notifications-and-session-continuity/) | – | Pro | – | – |
| Skills you can add | Yes | Yes | – | – | – | – |
| Controls the phone through Shizuku | Yes, off by default | – | – | – | – | – |
| Can be the assistant of the phone | Yes, tested in the emulator | – | – | – | – | – |
| Goals in the background, sub-agents | Yes | – | – | – | – | – |
| Reads PDF, Word, Excel, PowerPoint | All four, and scans | – | – | PDF and text files | – | – |
| Hands-free voice conversation | Experimental | Dictation and reading aloud | Plus | Pro | Dictation | Yes |
| Online models with your own key | No | – | Remote servers | Servers with the OpenAI API | – | – |
| Server for other apps | Yes | – | Plus | – | Yes | Yes |

**Choose LocalWits** if you want an assistant that acts: tools, MCP, skills, goals and control of the phone, with every permission in your
hands, and models of two formats in one list.

**Choose another one** if you need an iPhone app, pictures made on the phone, GGUF models on the graphics chip, or an app that has been
used on many phones for a long time. LocalWits is new, is not in an app store, and was tested on one phone, a Redmi Note 15 Pro 5G,
and in the emulator.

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
models, tools and skills that need it, and MCP servers. Models always run on the phone. Keys are encrypted with the Android Keystore.
Speech recognition always stays on the phone.

The web search sends what is searched for, and as every request your internet address, to its sources. Results come from
[Mwmbl](https://mwmbl.org) (CC BY-NC-SA 4.0), [Wikipedia](https://www.wikipedia.org) (CC BY-SA) and
[GitHub](https://github.com); each reply of the search names them. When the question fits, it also goes to Hacker News
(Algolia), Stack Exchange (CC BY-SA), Open Library, Crossref, Europe PMC, OpenStreetMap (ODbL), Wiktionary (CC BY-SA),
BBC News feeds (personal, non-commercial use), ExchangeRate-API, CoinGecko, Open-Meteo (CC BY 4.0), TheSportsDB,
MedlinePlus and the sources you add.

A model that may act without asking can be misled by what it reads on web pages or gets from servers. Think twice before
combining "Never ask" with Shizuku.

## Build it

```sh
git clone --recurse-submodules https://github.com/therealmomen/LocalWits
cd LocalWits
./gradlew assembleDebug
```

This needs the Android SDK with platform 37.2, NDK 30.0.16248370 and CMake 3.31.6. Gradle fetches the right JDK by itself.

```sh
./gradlew testDebugUnitTest lintDebug   # tests that need no phone
./gradlew :engine-llamacpp:connectedDebugAndroidTest   # needs a phone and a model, see LlamaEngineTest
```

| Module | Holds |
|---|---|
| `app` | user interface, agent loop, tools, server, remote models |
| `engine-api` | what every engine can do |
| `engine-llamacpp`, `engine-litert` | the engines |
| `mcp` | MCP client and small HTTP helpers |
| `skills` | reading, storing and running skills |
| `data` | database, settings, encrypted keys, Hugging Face |

### Releases

Set the version in `app/build.gradle.kts`, describe it in [CHANGELOG.md](CHANGELOG.md), and push a tag such as `v0.17.0`. The
workflow tests, builds and signs the APK and makes a draft of the release, to look at before it is public. It needs these secrets:
`SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS` and `SIGNING_KEY_PASSWORD`. Without them it builds
an unsigned APK, which Android does not install, and makes no release.

## Limits

See [docs/ROADMAP.md](docs/ROADMAP.md) for what is still open and what has been measured.

## Contributing

Issues and pull requests are welcome. Before a pull request, run `./gradlew testDebugUnitTest lintDebug`, and say what you tested
and on which phone. Never put keys, chats or models into an issue or a commit. [docs/DEVELOPERS.md](docs/DEVELOPERS.md) explains
skills and workflows.

## Contributors

- [therealmomen](https://github.com/therealmomen): idea, decisions and testing
- [Claude](https://claude.com/claude-code), an AI model by Anthropic: code, tests and texts, written with Claude Code

## License

Copyright (c) 2026 therealmomen. LocalWits is free software: you can redistribute it and change it under the terms of the GNU General
Public License as published by the Free Software Foundation, [version 2](LICENSE) or, at your option, any later version. It comes
without any warranty.

The published APK is built from this source without scrambling, so names of classes and functions in it are those of the source.
 The licenses of everything inside of the app are in [THIRD_PARTY_NOTICES.txt](THIRD_PARTY_NOTICES.txt) and in
the app under Settings > License. Models have licenses of their own.

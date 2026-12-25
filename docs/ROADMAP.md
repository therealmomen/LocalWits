# Roadmap

## Vision

LocalWits is a private AI assistant that belongs to its user: private by default, useful offline, and stronger online only when
the user chooses. It should be a real alternative to Gemini, Grok and Siri for everyday help, without making people feel limited
by privacy. A phone model will not match frontier cloud models in hard reasoning, long research or large coding jobs, and we say
so openly.

## Where we are

Version 0.14.1, 25 December 2026. **Working**: does what it says, tested. **Partial**: useful, with known gaps.
**Experimental**: there, but not reliable or not measured. **Missing**: not built.

| | Milestone | State | Main gap |
|---|---|---|---|
| 1 | Reliable agents | Working on the laptop | Reached its target there; the same tasks on the phone are still to be measured |
| 2 | Speed | Partial | Smooth on one phone, in LocalWits and in another app; other phones not measured; Vulkan compiles, not measured |
| 3 | Smart memory | Working on the laptop | Finding by meaning needs an embedding model; without one, only words are compared |
| 4 | Live talk | Experimental | Works with sound on the Redmi, delay measured; Arabic and interrupting by speaking still to be tested |
| 5 | Phone assistant | Working in the emulator | Not tried on HyperOS; wake word only investigated on paper |
| 6 | Reading documents | Partial | OCR reads English well; Arabic loses about one word in ten and all numbers in Arabic digits |
| 7 | Creating files | Working | Opened with LibreOffice only, not with Microsoft Office |
| 8 | Images, sound and video | Working on the laptop | Long recordings and video tested with one model and clear material only |
| 9 | Research and model choice | Working in the emulator | Live research tried with one question only |
| 10 | Extensions | Working in the emulator | No outsider has built a skill with the documentation yet |

## Milestones

One at a time, in this order. The state in the table changes only with a test or a measurement.

### 1. Reliable agents

Today: tools, goals, retries, sub-agents, MCP and Shizuku exist. Choosing tools and finishing tasks is unreliable.

- [x] One web search tool that picks its sources itself (Tavily, Brave, You.com, free sources)
- [x] Only the tools that fit each request
- [x] Better planning, progress that survives interruptions, recovery from errors
- [x] Automatic summaries when a long chat fills the context, instead of dropping old messages
- [x] Benchmark of 20 everyday tasks: same model, several runs each, some tasks kept unseen, results before and after

**Done when** the benchmark shows a clear, repeatable improvement.

Measured on 24 December 2026 on the laptop: the real app in the emulator with Gemma 4 E2B (GGUF, on the laptop's graphics
processor), each of the 20 tasks 5 times per round. The first two rounds after are of the same build. The last one is just
enough for the target of 15 more than before; rounds differ by several points by chance.

| Round | All 100 | 12 practice tasks | 8 unseen tasks | Average time |
|---|---|---|---|---|
| Before | 69 | 46 of 60 | 23 of 40 | 3.7 s |
| After, first | 85 | 57 of 60 | 28 of 40 | 4.8 s |
| After, second | 91 | 60 of 60 | 31 of 40 | 4.5 s |
| After milestones 2 to 10 | 84 | 57 of 60 | 27 of 40 | 4.0 s |
| 25 December, with the fixes below | 84 | 57 of 60 | 27 of 40 | 4.0 s |

- The prompt that is read got about 40% shorter; the time per task grew, because the app checks answers and tries again.
- An earlier build reached 80 with no gain in the unseen tasks (23 of 39): it was fitted to the practice tasks. After that, 16 more
  practice tasks were written, and no unseen one was looked into to improve something. By mistake, the text of the unseen task 13 and
  parts of the made-up web pages were seen while working on the files; nothing was changed because of them.
- Fixed on 25 December: calls that llama.cpp servers lose while streaming or hand over as Gemma writes them, tools that a model takes
  for skills, and answers that only announce something. A tool must not be called just "call": Gemma then never used it (0 of 15).
  These tasks do not contain such cases often enough to show a difference.
- Summaries of long chats were tried in the app: the context shrank from 5463 to 3275 tokens, and facts of the first message stayed known
- Open: the same rounds on the phone, where the model is slower and the user's own model is another one.

### 2. Speed

Today: CPU and GPU engines, heat control and a benchmark exist. Speculative decoding works for LiteRT on the GPU. For GGUF,
the app can guess ahead from the text of the chat; that is off, see below. Vulkan is untested.

- [ ] Main goal: a short time to the first word (loading, long prompts, tool descriptions)
- [x] The phone stays smooth while a model works. Cause: a graphics processor finishes a job before the screen has its turn, and
  single jobs took 30 ms (usual Gemma 4 E2B) to 246 ms (gemma-4-E2B-it-Uncensored-MAX). A low priority alone did not help. Now the
  jobs are cut into pieces (`share.cpp`). After a touch, or while another window is in front, only 3 ms of work are at the driver at a
  time; otherwise 12 to 18 ms, which is faster. The setting is on by default. Measured on the Redmi on 25 December 2026 with 1,219
  tokens to read; the smoothness while scrolling without a pause in LocalWits:

  | | Janky | Under 17 ms | Reads | Writes |
  |---|---|---|---|---|
  | No model | 0 to 0.15% | 95.5 to 100% | | |
  | Usual Gemma, not split | 3.0% (LOW) | 79% (LOW) | 314 to 319 | 7.2 to 7.5 |
  | Usual Gemma, split, scrolling | 0.02% | 95.2% | 215 to 232 | 6.6 to 6.8 |
  | Usual Gemma, split, not touched | | | 291 to 300 | 5.7 to 6.5 |
  | Uncensored, not split | 3.5% (LOW) | 79% (LOW) | 53 | 1.9 to 2.1 |
  | Uncensored, split, scrolling | 0.02% | 95.3% | about 37% of the jobs per second | |
  | Uncensored, split, not touched | | | 46 | 2.0 |

  - The first 4 to 8 seconds of the usual Gemma had only 85% under 17 ms (0.16% janky). The very first run of a model learns what its jobs
    cost: 139 instead of 300 tokens/s once for the usual one, 43 instead of 46 for the other.
  - Without drafts the text is the same split and not split (60 tokens, and 8 tokens of the uncensored file). With drafts it can differ
    from run to run, also when nothing is split.
  - The uncensored file is the reason why the graphics processor was 4 times slower than on 23 December: the usual file is as fast as
    before in the same build. It has no drafter.
  - GGUF on the CPU is smooth with nice 0 and 10 (at most 0.15% janky, 101 and 102 read, 5.6 written); 4 of 8 cores are used.
  - Another app in front (scrolling the main page of the Android settings while the uncensored file reads): not split (LOW) 13.5% janky,
    20% under 17 ms and 1% of frames over 300 to 500 ms; split 0.02% janky and 98.6% under 17 ms. No model: 0% and 100%. The model does
    about a third of its usual jobs per second meanwhile. The usual Gemma was not measured there.
  - Not measured: the screen off, and any other phone.
- [x] The first load of a model measures the graphics processor, and the CPU too if that is slow, and keeps the faster one. Usual Gemma: 4 s
  more, once. Uncensored: 71 instead of 7 s, once. Both stay on the graphics processor (CPU: 91 and 7.9 tokens/s, 6 and 0.8)
- [x] Speculative decoding for GGUF, as a setting that is off. The text stays exactly the same (tested). In the emulator on the
  laptop's processor with Qwen3 0.6B it was no gain: 17.4 instead of 18.8 tokens/s when changing code, 20.9 instead of 22.2 for
  a story, although it stops guessing when that does not pay. To be measured again on the phone with a bigger model
- [x] Shorter prompts: about 4,350 tokens became about 2,400 for a question with tools
- [ ] Test Vulkan and mixed CPU/GPU use, and keep them only if correct and faster. Vulkan compiles (8 MB more) and is in the test
  build only; it was not measured on the phone yet
- [ ] KV cache, context, RAM, heat and battery
- [ ] Recommend a model and settings for each phone in plain words

**Done when** gains are measured on the phone, other apps stay smooth meanwhile, and the 20 tasks score no worse.

### 3. Smart memory

Today: a list of up to 100 facts. The oldest are dropped silently. No search by meaning. Chats can be exported, but not encrypted
and without the memory.

- [x] Find facts by meaning and use only the relevant ones
- [x] Replace outdated facts, notice contradictions, never drop anything silently
- [x] Search, edit and delete everything
- [x] Encrypted export and import of chats and memory, because uninstalling deletes them

**Done when** it recalls the right facts in a fixed test, including changed ones.

Measured on 24 December 2026: the right fact came for 29 of 30 questions by meaning (with an embedding model) and 10 of 30 by
words alone. In the emulator, all chats came back from a backup after the data of the app had been erased, and a wrong password
changed nothing.

### 4. Live talk

Today: works on the phone with sound, as an experiment. Silence before the first word, on the Redmi with Qwen3.5 0.8B Q8 and medium
thinking (at most 150 tokens) on 25 December 2026: 6.6 s for small talk, 30 s for a fact with a web search, of which 21 s were the
search itself. 8 of these came from a search server that did not answer; without it, searches took 0.8 and 4.8 s. Before the work of
this day it was 52 s for anything.

- [x] Natural spoken conversation, spoken while the reply is still being written
- [ ] Interrupt it at any time: by a tap it is built, by speaking it is not tested
- [ ] Offline speech recognition and voices, including Arabic

**Done when** a conversation works offline in English and Arabic, with the delay measured.

### 5. Phone assistant

Today: app shortcuts and scheduled goals exist. It cannot be the default assistant.

- [x] Default assistant where Android allows it, opened by long press over other apps (emulator with Android 17)
- [x] Context of the screen, only with permission. Android 17 needs two new declarations for it
- [x] Calendar, contacts, calls, messages, reminders and alarms, each with its own permission. Tested in the emulator: "Call Sara"
  and "Send Sara a text message" find the contact, ask first, and then really call and send
- [x] Routines and shortcuts without starting a chat
- [ ] Wake word: a short investigation with measured battery use, not a promise. On paper: the chip that listens for "Hey Google"
  with little power is closed to other apps, because Android gives `MANAGE_HOTWORD_DETECTION` only to preinstalled ones. Listening
  on the processor is possible, but the [Open Home Foundation](https://openhomefoundation.org/blog/a-big-win-for-android-interoperability/)
  reports a case in which the battery use rose from about 1% to 15%. The same page says that the EU ordered Google in July 2026 to
  open this to other apps. Advice: wait for that. Nothing was measured on the phone

**Done when** common daily tasks work without opening the app.

### 6. Reading documents

Today: text, Word and PDF (Android 15 or newer). Search by words, spelling and meaning exists.

- [x] Scanned PDFs with OCR, English: Tesseract 4.9.0 with tessdata_fast on the phone, up to 40 pages, app 6 MB larger. 0 of 285 words wrong on clean test
      pages, one of them with two columns; 0 of 113 on a simulated photo. Made-up test pages, no real scans yet. Photos give their text to models that cannot see
- [ ] Scanned PDFs with OCR, Arabic: 25 of 242 words wrong or missing on three pages, although each page is read in two sizes. None of 6 numbers in Arabic digits
      was right, so they are replaced with "[unreadable number]". A larger data file for Arabic might do better, but is a download
- [x] Excel, PowerPoint, very large files, and PDF on Android 12 to 14 when their Google Play system updates are recent (built, but
  not tried on such a phone)
- [x] Knowledge bases with answers that name the file and place

**Done when** answers on a fixed set of files are right and name the correct source.

### 7. Creating files

Today: only text and code files in projects.

- [x] First PDF, Word and simple spreadsheets
- [x] Presentations: a title slide, bullet points, numbered lists, tables and Arabic; a full slide goes on on the next one. No pictures
- [x] Preview, edit and share in the app

**Done when** the files open correctly in common office apps.

Tested on 24 December 2026: LibreOffice opens the Word, Excel and PowerPoint files with headings, lists, tables, Arabic and sums, also one that
was changed in the app. Microsoft Office and Google Docs were not tried. A small model sometimes leaves out a part it was asked for.

### 8. Images, sound and video

Today: images and sound work with suitable models. No video.

- [ ] Better image understanding
- [x] Transcribing of recordings of any length, cut at pauses
- [x] Video, as still frames plus sound
- [ ] Works together with agents, documents and memory

**Done when** (suggested, not decided) a fixed set of pictures and recordings scores better than before.

Measured on 24 December 2026 with Gemma 4 E2B on the laptop: in a recording of 69 seconds, spoken by a simple robot voice, 32 of 172
words were different (numbers written as digits count as different); 35 without cutting it. For a video of three steps it named every
step and time correctly, after each picture got its time in the corner. Before that it mixed up the times.

### 9. Research and model choice

Today: two engines, online services and a warning before a phone chat goes online exist.

- [x] Research over many sources with links. Built, and measured with made-up pages and once with the internet
- [x] Suggest a stronger model for hard tasks, and always ask before a chat goes to an online service

**Done when** (suggested, not decided) every statement in a fixed set of research reports is backed by the page it links to.

Measured on 24 December 2026 with Gemma 4 E2B and three questions with made-up pages: 26 of 48 sentences had a link, none had a number
that is not in its source, and 8 of 9 expected facts were there. Read by hand, the sentences without a link were headings,
introductions, remarks about what the sources leave open, and about five conclusions. On 25 December, a conclusion from several
sources gets the links of all of them: 29 of 45 have a link, and the other 16 are only headings, introductions and remarks. An order hidden in a page was not followed.
A live report on fasting took 56 seconds with the model on the laptop and about 1.1 MB of internet. All 10 statements had links; one
of them was compared with its page and is right.

### 10. Extensions

Today: MCP, skills and a local API exist.

- [x] Documentation for developers
- [x] Reusable workflows built on skills and goals
- [ ] Better integrations without filling up the core app

**Done when** (suggested, not decided) someone who does not know the code can build a skill with the documentation alone.

## Rules for every milestone

- Improve what exists instead of building it twice.
- Mark each feature as working, partial, experimental or missing.
- An assistant must not slow the phone down. Dropped frames are measured while a model writes.
- Check stability, ease of use, memory, battery, long chats, large documents and what happens when Android closes the app.
- No fakes, no placeholders shown as finished, no claims without measurements.
- Permissions the user controls, including Shizuku, are a feature and not a weakness.
- On the user's phone touch only LocalWits: no other apps, personal files, accounts or system settings without permission. Alarms
  and settings are tested in the emulator.
- The app and its tests are sparing with the internet.
- The code is open source under the GNU GPL, version 2 or later, since 25 December 2026. A release needs the OK of the owner.
- Work in small steps. Commit the milestone, report what was tested and measured, then wait for the user's OK.

## Decisions

Suggested by the user, who can change them:

- **Memory:** save, show "Remembered" with an undo button, and offer a setting to ask first.
- **Web search and online tools:** ask once per tool or service, with a setting to ask every time.

---

## What was built until 0.13.1

The app is called LocalWits. It was LocalMind until 23 December 2026; the code, the folder and the application id
`com.localmind.app` keep the old name, so that installed versions can be updated. The numbers in this part are those of the first
nine milestones, not of the ones above.

1. **Done:** project setup, theme, navigation, Room and DataStore
2. **Done:** llama.cpp engine (CPU) and streaming chat
   - **Done after it, ahead of 5 and 8:** the + menu (photos, camera, sound, recording, documents), vision and audio in
     llama.cpp, system instructions and settings for all models and for each one, thinking levels
3. **Done:** LiteRT-LM engine on the GPU, with a list of LiteRT models to browse, filter and download in the app
   (engine was 5; moved up on 23 December 2026)
4. **Done:** model manager for the rest: GGUF browsing, storage location, renaming, Hugging Face
   account
5. **Done:** advanced settings (all models, one model, one chat), instruction templates, Prompt Lab, benchmark
6. **Done:** MCP client, tool-call loop with approval, tools of the app, Shizuku
7. **Done:** skills in the format of Edge Gallery, eight built in
8. **Done:** remote models, server, voice, document search, sharing, shortcuts, heat and battery
9. **Done:** README, tests, workflow for releases

### Added on 23 December 2026

- **Agent freedom (6, 7).** The user decides how far the model may go on its own: ask before every call, always allow
  chosen tools, or full autonomy with no questions. Step limits can be raised or switched off. The step log and the
  stop button stay available at every level.
- **Shizuku (after the tool loop in 6, with the skills in 7).** Tools that run with ADB-level rights through Shizuku,
  without root: shell commands, starting and stopping apps, installing and removing them, system settings, permissions,
  reading the screen, tapping and typing. They work with any loaded model and follow the freedom level above, full
  autonomy included. Off until the user turns them on and grants access in Shizuku. Every command and its output goes in
  the step log. Text from web pages and MCP servers can try to steer the model, so the app says this plainly when full
  autonomy and Shizuku are switched on together. Shizuku has to be started again after a reboot on phones without root.
- **GPU (2, 3).** The target phone has a MediaTek MT6878 with a Mali GPU. llama.cpp's OpenCL backend is made for
  Adreno, which is why PocketPal stays on the CPU there; Edge Gallery reaches the GPU through LiteRT-LM. So LiteRT-LM
  comes first, and llama.cpp with Vulkan is used only if it measures correct and faster on the phone. That measurement
  is still open after 5: llama.cpp 1.2.0 needs a C++ compiler on the build machine for it (`gcc-c++` on Fedora), and builds a
  shader compiler into the app. The setting for GPU layers comes with it.
- **Live stats (2, 5).** While a model runs: tokens per second for prompt and reply, time to first token, token counts,
  context use, load time, RAM, CPU or GPU in use, temperature and battery. Saved with each reply, so they can be
  looked up later.
- **Settings freedom (5).** Every parameter the engine offers can be changed, globally, per model and per chat.
  Unusual values cause a warning, not a refusal.
- **Hugging Face account (4).** Sign in from the app to reach gated and private models, next to the option of pasting a
  token. Either is kept in Keystore-backed storage and is never required for public models.
- **LiteRT model list (3).** Browse and search Hugging Face for LiteRT-LM models inside the app and download them there:
  in the background, with progress, pause, resume and cancel. Filters, which can be combined: uncensored, fits this
  phone's memory, runs on the GPU, thinking, vision, tools, size, model family, licence, no login needed, and sorting by
  downloads, likes or date. "Uncensored" follows the names and tags that authors give their models (uncensored,
  abliterated), so it is a hint and not a guarantee. A filter shows only what the model page really states. Milestone 4
  uses the same list and downloads for GGUF.

### Added in 0.10.0

- **Goals.** The app keeps the plan and gives the model only the current step with the results so far, because small models
  lose the thread in long conversations. The work is saved after every step and goes on after an interruption. A model
  must be able to follow a plan; with models under about 2 billion parameters it is a matter of luck.
- **Android's limits.** While a model is loaded, the service keeps the app alive. A goal that begins while the app is closed
  may only run for minutes at a time unless the user lifts the battery limits; the Agents page offers that. Some makers
  end apps in the background regardless.
- **Sub-agents take turns.** A phone has memory for one model, which writes one text at a time.
- **Search by words.** SQLite FTS4 with BM25 ranking: built into Android, no memory while nobody searches, 10,000 passages
  in under 0.1 s on a computer. FTS5 is not guaranteed on every phone. The search by meaning came in 0.13.0.
- **Self-repair.** A model can read the problems and change a short list of settings, each with its own permission. It can
  never change permissions, keys, servers or instructions.

### Added in 0.11.0

- **Faster downloads.** Several connections fetch pieces of 1 to 32 MB (4 at once, 1 to 8 in the settings). A journal beside
  the file notes how far each piece is, so a pause, a lost network or an ended app never fetches a piece again; only what
  was on its way in that moment is lost. Downloads begun by older versions go on. When a server refuses, the others take
  over until one connection is left. A server that only sends whole files gets one request.
  Measured with a file of 19 MB, first half the old way, second half the new way: 2.0 and 2.7 MB/s. Against a server
  that limits each connection: 1.9 s and 0.6 s for 18 MB. How much it helps depends on what limits the connection.
- **Technical details in the catalog**, read only when they are opened (32 KB of the file). LiteRT files do not state how much
  memory their context takes, and their number of parameters is taken from the name.

### Added in 0.12.0 and 0.13.0

- **Services and code.** One key per service. Tested with a scripted service, not with a real key.
- **Search in three ways.** Words, similar spelling (from the word list of the same index) and meaning. The results are joined
  by their places in each list, as their scores cannot be compared. For the meaning, Granite Embedding 107M (384 numbers per
  text) runs in llama.cpp, and sqlite-vec 0.1.9 compares one byte per number: 20,000 vectors in under 20 ms on a computer.
  New texts are read only while no model writes and the phone is cool; the model leaves the memory after a minute.
  Texts under 25 characters are left out, because to this model they are similar to everything. The limits for what counts as
  found (0.55, and at most 0.08 below the best) come from a few test questions, so unfitting results still occur.
  USearch and Tantivy would add libraries without finding more at this size.
- **Tokens of attachments.** Exact for GGUF models, whose tokenizer is on the phone. LiteRT-LM has no counter and services
  would need the file first, so there the numbers are estimates.
- **Numbers in tool calls of LiteRT models** arrived as null, because Android's JSONObject does not know the number class of
  Gson. Timers, alarms, taps and MCP tools with numbers failed. Fixed in 0.13.0.
- **Privacy switches.** "Local only" does not block downloads that the user starts, nor shell commands of a model. The warning
  about keys and passwords goes by patterns and can miss some.

### How things are, and what is still open

- **Thinking levels.** The app reads from a model's chat template what it can do. Models with efforts of their own are
  asked for them; for the others the engine ends the thoughts after about 100, 400, 1000 or 2500 tokens. Some models
  whose template only allows for thoughts (such as LFM2.5) are offered levels although they rarely think.
- **Vision and audio in GGUF models** need a second file (mmproj), which the user adds in the model's settings. The
  download list of milestone 4 should fetch it together with the model.
- **Documents** are put into the prompt as text, so long ones do not fit the context; that takes the document search of
  8. PDF needs Android 15; scanned pages have no text. Exported chats contain the names of attachments, not the files.
- **Measured on the phone (MT6878, CPU):** Gemma 4 E2B Q4_0 reads 135 tokens/s, writes 8, and takes 5 to 6 s for an
  image. Qwen3 0.6B Q4_0 reads 245 and writes 32. Four fast cores beat six or eight. The 8-bit context made Qwen3 30%
  faster and left Gemma as it was. KleidiAI brought nothing.
- **Measured on the same phone (GPU, LiteRT-LM 0.21.0):** Gemma 4 E2B reads 242 tokens/s and writes about 7, up to 14.5
  for code, where speculative decoding helps; an image takes 6 s. Qwen3 0.6B reads 226 and writes 19 with the file made for
  GPUs (`wi4b32`), and only 5.5 with the plain 8-bit file. So the GPU reads Gemma's prompts faster, but llama.cpp on the
  CPU still writes prose as fast or faster. The first load of Gemma takes about 40 s, later ones 5 to 10 s.
- **LiteRT-LM** stores prepared files next to a model, 1.9 GB for Gemma 4 E2B; the app shows them and deletes them with the
  model. It has no min-p, batch size or context compression, so these settings are hidden. Old `.task` files do not open.
  Models for an AI chip (NPU) are refused.
- **The model list** reads the abilities from the first 32 KB of a model's file. Models that need a login show no
  abilities until there is an account (4). "Runs on the GPU" leaves out files that are marked as CPU only; whether the
  GPU of a phone manages a model shows when it is loaded, and the app falls back to the CPU.
- **GGUF list (4).** Searched on Hugging Face page by page, about 60 KB for 20 models. The vision part is fetched after the
  model. Models split into several files are left out.
- **Account (4)** works with an access token, encrypted with a key in the Android Keystore. Signing in through the
  browser needs LocalWits to be registered as an app at Hugging Face, which only the user can decide.
- **Storage (4)**: inside the app or on a memory card; the choice only shows while a card is in the phone. Models that are
  already there cannot be moved yet.
- **Not tried yet (4):** a memory card.
- **Settings (5).** A chat can differ from its model in everything about replies; what matters for loading (context, cores,
  flash attention, loading the file, stretching the context) belongs to the model. Unusual values only cause a warning. Stop texts count in the
  answer, not in the thoughts. Without flash attention, llama.cpp can compress only half of the context.
- **Benchmark (5).** Uses normal replies, so both engines are measured alike. Qwen3 0.6B Q4_0 with 2, 4, 6 and 8 cores
  writes 28, 32, 26 and 21 tokens/s.
- **Engine test** `LlamaEngineTest.expertSettings` compiles but has not run on the phone: installing test apps needs a tap there.
- **Open:** formulas in replies show as LaTeX source; GPU layers for GGUF models (see GPU above).

#### Agents, skills, server and voice (6 to 8)

- **Tested on an emulator (Android 17), not yet on the phone:** tool calls with Qwen3 0.6B in both engines, an MCP server
  on the laptop, skills, Shizuku (shell and reading the screen), remote models, the server, sharing, shortcuts, landscape.
- **Small models** often pick the wrong tool or none. Every tool also costs context, so switch off those you do not need.
- **Tools are on by default** for every model. Their descriptions are shortened, and if need be left out, so that they take
  about a third of the context. The first reply of a chat takes longer because of them, above all on the CPU. Models
  without a place for tools in their template get them as text; very small ones still do not use them.
- **MCP:** keys, other headers, and sign-in through the browser (OAuth with PKCE and automatic registration). Tested with
  Tavily on the phone (Gemma 4 E2B, GPU) and with a server of our own for the sign-in, not yet with an account at Notion,
  Linear or others. Servers without automatic registration, such as GitHub, need an access token as the key. Programs that
  run on a computer (stdio servers) need a bridge to HTTP there. Brave has no server of its own that is known to us, so web
  search calls its API directly.
- **Skills** from an address: a web server does not list its files, so the app fetches those that SKILL.md and the pages name.
  Importing a folder is complete. From `run_intent`, only email and text messages work.
- **Document search** goes by words; since 0.13.0 also by similar spelling and by meaning.
- **Voice** uses the recogniser and the voice of Android, not a speech model of its own. Only the start of listening was tried.
- **Heat:** Android's own levels decide. The limit has not been reached in a test.
- **The server** stops when Android ends the app. It answers one request at a time.
- **The workflow on GitHub** built and tested the app for the first time on 24 December 2026. Releases are signed and uploaded by hand.

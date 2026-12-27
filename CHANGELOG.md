# Changelog

## 0.17.1

- Phone tools with Shizuku work on phones where its helper service crashed, such as with HyperOS
- Clearer messages when Shizuku is not ready, and a button that opens it

## 0.17.0

- A “Search the web” button in the + menu makes the model search for the next message. Without it, chats do not search

## 0.16.1

- Models no longer doubt, or want to search the web for, what you told them

## 0.16.0

- /usage shows the tool calls of a chat and the credits of your Tavily key
- Web search has its own section with a “Search with” choice: automatic, built-in, Tavily, Brave, You.com or an MCP server
- More built-in sources on a page of their own: Hacker News, Stack Overflow, Open Library, Crossref, live weather and coin prices
- Built-in search also has news (world and Arabic), currency rates, dictionary, places, health, science preprints, other questions and answers, and sports
- Add your own search sources: a feed, a search address or a page
- Shorter instructions and tool descriptions leave more room for the chat

## 0.15.0

- Online models are removed: LocalWits runs models on the phone only. Connected services, their models and their stored keys are
  deleted when the app starts. Web search, MCP servers and model downloads stay
- Online speech recognition is removed: what you say never leaves the phone

## 0.14.1

- LocalWits is open source under the GNU General Public License, version 2 or later
- The app is no longer scrambled: names of classes and functions in the APK are those of the source
- Making a file (PDF, Word, Excel, PowerPoint and others) no longer crashes on Android 12

## 0.14.0

- Agents finish more tasks: the app offers only the tools that fit, checks the answer and tries again, and long chats are summed up
  instead of losing their beginning
- LocalWits can be the assistant of the phone: it opens over other apps, and with your permission reads the screen, the calendar and
  contacts, sets reminders, calls and sends messages. Routines start from the home screen
- Memory finds facts by meaning, replaces outdated ones and never drops any silently. Backup of chats and memory behind a password
- Reads Excel and PowerPoint, and answers name the page, sheet or slide
- Reads the text of scanned PDFs, and of photos for models that cannot see, on the phone. English works well. Arabic is for getting the
  gist: about one word in ten is wrong or missing, and numbers in Arabic digits are left out because they cannot be read reliably
- Makes PDF, Word, Excel and PowerPoint files that you can look at, change, save and share
- Videos as still pictures with sound, and recordings of any length written down
- `/research` reads many pages and links its statements to them. Hard questions can go to a stronger model, after asking you
- Workflows: skills with fixed steps
- Live talk (experimental): speak with a model and hear its answer while it is still being written. The screen shows what the model is
  doing: thinking, searching and for what, reading, answering. You can choose a small model of its own for talks and how much it
  thinks there, answer a question for permission with yes or no, and interrupt with a tap
- Clear questions about facts are looked up on the web before the model answers, in talks and chats, because small models make up facts
  with confidence. When no search worked, the app says that the answer is not checked. Greetings, stories and jokes are not searched for
- "Allow" for a web search now counts for this one search only. Before, it was remembered silently. Only "Always allow" is remembered,
  and permissions for the web given before this version are asked for again
- A search server that does not answer no longer delays every search
- GGUF models that cannot go back in what they have read, such as Qwen3.5, no longer read the whole talk again with every question
- Replies no longer come back empty when they begin at the moment in which the model finishes something else
- The phone stays smooth while a model works on the graphics chip, and the app measures once per model whether the graphics chip or
  the processor is faster
- Tool calls of LiteRT models without quotation marks work instead of failing, and models no longer stay slow when the app was opened
  while it was already open
- A section for the built-in search on the Agents page: choose its sources and try it

Known limits:

- Live talk was timed on one phone (Redmi Note 15 Pro 5G) with Qwen3.5 0.8B and medium thinking: about 7 seconds to the first word for
  small talk, and mostly 10 to 30 seconds when it searches the web, sometimes up to a minute. Less thinking or a smaller model answers sooner
- Small models get facts wrong even with search results, and sometimes answer in the wrong language
- Interrupting a talk by speaking and talks in Arabic are not tested well yet
- GGUF models run on the processor only

## 0.13.1

First public release.

- Chat with models that run on the phone: GGUF files with llama.cpp on the CPU, `.litertlm` files with LiteRT-LM on the GPU or CPU
- Find and download models from Hugging Face inside the app, with several connections and a check of the file
- Photos, sound and documents for models that understand them, with the number of tokens before you send
- Agents: tools of the app, MCP servers, skills, goals that go on in the background, sub-agents, and control of the phone through Shizuku.
  You decide what needs your permission
- Search in your documents and chats by words, similar spelling and meaning
- Online models of API services with your own key, in one list with those on the phone. Every chat shows with an icon and a
  color who answers, and you are asked before a chat leaves the phone
- Web search without a key: Mwmbl, Wikipedia and GitHub at the same time, and You.com if you switch it on; or Tavily and Brave
  Search with your key
- Projects in which a model writes, runs and repairs HTML and JavaScript
- Optional privacy switches such as an app lock and "local only"
- No account, no ads, no analytics

Known limits:

- API services were tested with a scripted service, not with real keys of every provider
- Small models often pick the wrong tool, or none
- Some phones end apps in the background; the Agents page offers to lift the battery limit
- The search by meaning also brings some results that do not fit

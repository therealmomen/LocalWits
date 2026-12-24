# Changelog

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

# Extending LocalWits

There are four ways to add something without changing the app:

| Way | For | You write |
|---|---|---|
| Skill | teaching a model how to do a task | a text file |
| Skill with a script | calculations, web services, interactive pages | a text file and HTML/JavaScript |
| Workflow | a fixed series of steps, also every day by itself | a text file with a numbered list |
| MCP server | tools that run on another machine | any MCP server that speaks HTTP |

Other apps can also use the model that LocalWits has loaded; see [the local API](#the-local-api).

## Your first skill

Make a folder called `tea-timer` with one file called `SKILL.md`:

```markdown
---
name: tea-timer
description: Start a timer for tea with the right time for each kind.
---

# Tea timer

1. Find the kind of tea in the message: green is 2 minutes, black is 4, herbal is 7. Ask if none is named.
2. Call `set_timer` with these minutes and the kind of tea as the label.
```

Add it on the page **Agents**, under Skills: choose the folder on the phone, or give the https address of the folder on a web server.
Then write `/tea-timer green` in a chat, or simply "green tea please".

- The block between the two `---` lines is required, and in it `description`. The model sees only the description until it needs the
  skill, so say there when to use it. The text below is what it gets then.
- The name of the folder is the name of the command. A skill cannot have the name of one that belongs to the app.
- Write short, numbered instructions and name the tools exactly. Small models follow these best.

### All fields

| Field | Meaning |
|---|---|
| `name` | shown to the user |
| `description` | required; when to use it |
| `homepage` | an https address |
| `require-secret` | `true` when a script needs a key. The user enters it on the Agents page. The model never sees it |
| `require-secret-description` | where to get the key |
| `workflow` | `true` for a [workflow](#workflows) |
| `repeat` | workflows only: `hourly`, `daily`, `weekly` or a number of minutes, at least 15 |
| `at` | workflows only: time of the first run, such as `07:30` |

These may also stand below `metadata:`, as in the skills of Google AI Edge Gallery, whose format this is.

## Skills with a script

Put a page into `scripts/index.html` that defines one function:

```html
<!DOCTYPE html>
<script>
window['ai_edge_gallery_get_result'] = async (data, secret) => {
  const { celsius } = JSON.parse(data);
  if (typeof celsius !== 'number') return JSON.stringify({ error: 'celsius has to be a number' });
  return JSON.stringify({ result: `${celsius * 9 / 5 + 32} °F` });
};
</script>
```

and say in `SKILL.md` how to call it:

```markdown
Call the tool `run_js` with the skill `fahrenheit`, the script `index.html` and the data `{"celsius": 21}`.
```

`data` is the text from the model, and `secret` the key of the user, or empty. The function returns an object, or its JSON:

| Key | Meaning |
|---|---|
| `result` | what the model gets: a text, or an object |
| `error` | what went wrong. The model reads it and can try again, so say what is right |
| `image` | `{"base64": "…"}`, a picture for the user |
| `webview` | `{"url": "page.html", "aspectRatio": 1.5}`, a page from the folder `assets`, or an https address, shown in the chat |

A script has 90 seconds. It runs in a web page of its own: it can reach the internet unless the user has chosen "Local only", but not
files, the location or the data of other skills. The user is asked before a script runs, and can allow it for good for each skill.

## Workflows

In a normal skill the model decides what to do next. In a workflow the app does: each entry of the numbered list becomes one step, with
all tools, and with the results of the steps before it. This is more reliable with small models, and it goes on in the background.

```markdown
---
name: morning-news
description: A short overview of the news about a topic every morning.
workflow: true
repeat: daily
at: 07:30
---

1. Search the web for the news of today about: {input}. Write down the five most important with their source.
2. Leave out what is not from the last two days.
3. Write an overview in five sentences, each with its source.
```

`/morning-news space` starts it; `{input}` is what follows the name. Progress and result are on the Agents page, where it can also be
stopped or deleted. When a step fails, the model plans another way for the rest. Lines that are further in belong to the step above
them; text outside of the list is for people only. `compare`, which comes with the app, is an example.

## MCP servers

Add the address on the Agents page. Streamable HTTP and SSE work; servers that are started as a local program do not. Keys go into a
header, and a sign-in through the browser works with OAuth. For good results with small models:

- Few tools with clear names. A model on a phone sees only those that fit the conversation, chosen by the words in their names and
  descriptions.
- Short results. Long ones are cut to about a fifth of the context.
- Errors that say what to do instead.

Without a mark that a tool only reads, the user is asked before each use until they allow it for good.

## The local API

Switched on in the settings, LocalWits offers the loaded model with OpenAI's chat API: `GET /v1/models` and
`POST /v1/chat/completions`, with streaming, tools and pictures as `data:` addresses. The settings show the address and the key.

```sh
curl http://ADDRESS/v1/chat/completions -H "Authorization: Bearer KEY" -H "Content-Type: application/json" \
  -d '{"messages": [{"role": "user", "content": "Hello"}]}'
```

There is one model and it does one thing at a time, so a request may have to wait for a chat.

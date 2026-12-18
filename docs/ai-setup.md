# Optional AI

Folio works completely without AI. If you want to ask a model about a passage or a piece of handwriting, you connect your own account with the provider. Requests go straight from your device to that provider and are billed to you by them.

## On Android

**… → Settings → AI connections**

| Provider | How to connect | Works in a build from this source |
|---|---|---|
| Claude (Anthropic) | Paste a personal API key from the Anthropic Console. It starts with `sk-ant-` | Yes |
| Gemini (Google) | Paste a personal API key from Google AI Studio | Yes |
| Gemini through a Google account | Sign in with Google | Only if you build with your own Google Cloud client (see below) |
| ChatGPT through an OpenAI account | Sign in with OpenAI | Only if you build with an OpenAI-approved client and a web domain you control (see below) |

Then lasso some ink, or select text, and choose **Ask AI**. The panel shows a picture of exactly what you selected, the model and the company it goes to. Send stays unavailable until there is a selection and a question, and nothing leaves the device before you press it. Notes in a project kept on this device cannot be sent.

Keys are stored encrypted with a key from the Android Keystore, in storage that Android does not back up. They are not synced and not included in archives. **Remove key** deletes this device's copy; delete the key itself with the provider.

### Account sign-in in your own build

The two sign-in options need public client identifiers that belong to whoever publishes the app, so they are not in this repository. Copy the lines you need from [folio.properties.example](folio.properties.example) into `~/.gradle/gradle.properties` and fill them in. Without them, those buttons say that setup is required and contact nothing. Never put keys, client secrets or tokens in that file.

## On the Mac

Choose **Research → Ask About Selection** (⇧⌘A), then pick a service in the panel.

| Service | What you need |
|---|---|
| Claude | An Anthropic API key. The default model is `claude-opus-5-5`; you can type another |
| OpenAI | An OpenAI API key and a model name |
| Ollama on This Mac | [Ollama](https://ollama.com) running on this Mac with a model you have pulled. Nothing leaves the Mac |
| Offline demonstration | Nothing. A scripted reply, to see how the panel works |

Keys are kept in the Keychain, available only when the Mac is unlocked and only on this Mac. Folio keeps a local count of requests and tokens per model so you can see your usage; it does not keep the text.

## What is sent

Only what you chose: your question, the selected text, a picture of the selected ink or page area, and any passages you ticked as evidence. A reply that cites a passage Folio did not send, or quotes it differently, is rejected rather than shown as sourced. The reply stays in the panel until you insert it into your draft (one step you can undo) or save it as a note.

See [PRIVACY.md](../PRIVACY.md) for how this fits with everything else Folio does with your data.

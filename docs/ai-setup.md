# Optional AI

Folio works completely without AI, and on a new install it contacts no AI service.

## Without any account

Select ink, text or a passage, choose **Ask**, then **Look in my papers and notes**. Folio answers with the exact passages that use the words of your question, each with a link to its page. Nothing is sent, and it works for private notes too. It finds words, not meanings, and says which papers it could not search.

## With a connected account

This lets Folio send requests itself, so allow it first: turn off **Never contact AI services** (Android: **… → Settings → Outside AI**; Mac: **Settings → AI**), or choose **Connect an account** where Folio offers it. Requests go straight from your device to the provider and are billed to you by them.

### Your ChatGPT plan

On the Mac, choose **ChatGPT (Your Plan)** in **Settings → AI**. On Android, choose **ChatGPT** in **… → Settings → AI connections**. Then choose **Continue with ChatGPT**. Your browser opens OpenAI, where you sign in and allow Folio to use your plan. ChatGPT Plus and Pro can be used this way. What you send counts toward your plan's limits, which you can see and set per app under **Manage usage**. If the plan cannot be used, Folio says so and charges nothing else.

Folio never sees your password. The sign-in is kept in the Mac's keychain, or encrypted on the tablet, is not synced, and ends with **Sign Out** (Mac) or **Disconnect** (Android). This follows [OpenAI's documentation for open-source and locally installed apps](https://developers.openai.com/siwc/token-sharing-open-source), which does not mention Android, for or against. Folio on Android is open source, runs on your own device and follows the same steps. If OpenAI should refuse it there, use OpenRouter instead.

### One sign-in for several makers, no key

Choose **Sign in with Google · OpenRouter** (Android: **… → Settings → AI connections**; Mac: **Settings → AI**). Your browser opens [OpenRouter](https://openrouter.ai), where you pick Google or another way to sign in, check the spending limit Folio suggests, and approve. Come back to Folio and ask.

- One account reaches models from Anthropic, OpenAI, Google and others. Folio starts with **Free models, picked automatically**, which has a daily limit. Other models are charged to your OpenRouter account.
- A Claude or Gemini subscription cannot be used by another app this way. Anthropic bills linked apps to organizations that already pay for its API, through a server Folio does not have, and Google bills the project of the app's developer. Claude and Gemini models still answer in Folio through OpenRouter, charged to your account there: choose **Claude** or **Gemini**, then **Use Claude in Folio**.
- **Disconnect** removes the connection from this device. To end it everywhere, delete the key named Folio at openrouter.ai/settings/keys.

The rest of this page is for people who prefer a key from one provider.

## What to do with it

On Android, **… → Ask AI** opens the AI studio. Select ink or text first to ask only about that. Each feature shows what it will send, and nothing is sent before **Send**. Web search needs the OpenRouter account and costs credit, also with a free model. Reviewing cards, voice notes and reading aloud work without any account.

Answers can be wrong, and free models more often so. Marks, citation checks and contradictions are hints to look again, not verdicts.

## On Android

**… → Settings → AI connections**

| Provider | How to connect | Works in a build from this source |
|---|---|---|
| Claude (Anthropic) | Paste a personal API key from the Anthropic Console. It starts with `sk-ant-` | Yes |
| Gemini (Google) | Paste a personal API key from Google AI Studio | Yes |
| Gemini through a Google account | Sign in with Google | Only if you build with your own Google Cloud client (see below) |
| ChatGPT, with your Plus or Pro plan | Continue with ChatGPT | Yes |

Then lasso some ink, or select text, and choose **Ask AI**. The panel shows a picture of exactly what you selected, the model and the company it goes to. Send stays unavailable until there is a selection and a question, and nothing leaves the device before you press it. Notes in a project kept on this device cannot be sent.

Keys are stored encrypted with a key from the Android Keystore, in storage that Android does not back up. They are not synced and not included in archives. **Remove key** deletes this device's copy; delete the key itself with the provider.

### Account sign-in in your own build

The two sign-in options need public client identifiers that belong to whoever publishes the app, so they are not in this repository. Copy the lines you need from [folio.properties.example](folio.properties.example) into `~/.gradle/gradle.properties` and fill them in. Without them, ChatGPT uses your own plan, and Gemini offers OpenRouter or a key. Never put keys, client secrets or tokens in that file.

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

## Reading and keeping an answer

An answer is made of sections. Touch one to **Keep**, **Edit**, **Rework** or see **More**. Kept sections go on the page, into your draft after the paragraph with the cursor, into a new draft or into another note, and one Undo takes them back.

Under a section Folio says what it could check by itself: whether a quotation stands word for word in what was sent, whether a number does, and whether a sum comes out. None of this says that a claim is true.

## Cost

The button that asks says what it can cost: free, your plan, or the most it could be. Folio counts every byte as a token, so the real cost is lower. **Limits and record** sets how far Folio may go (**On this device**, **Balanced** or **Deep**), the most for one request and for a month, and lists what was asked and what it cost, without any words from your notes. If a service does not say beforehand what it charges, Folio does not send until you allow that.
